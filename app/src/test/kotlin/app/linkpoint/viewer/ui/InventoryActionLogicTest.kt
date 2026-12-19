package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.model.InventorySortOrder
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.SaveOutfitResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class InventoryActionLogicTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val texturesId = UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val notecardsId = UUID.fromString("00000000-0000-4000-8000-000000000003")
    private val landmarksId = UUID.fromString("00000000-0000-4000-8000-000000000004")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-00000000000e")
    private val customFolderId = UUID.fromString("00000000-0000-4000-8000-0000000000aa")
    private val nestedCustomId = UUID.fromString("00000000-0000-4000-8000-0000000000bb")
    private val trashedSubfolderId = UUID.fromString("00000000-0000-4000-8000-0000000000cc")

    private val landmarkItem = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000001"),
        parentId = landmarksId,
        name = "clubhub Arrival",
        assetType = 3,
        invType = 3,
        description = "Live music venue",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000001"),
    )
    private val notecardItem = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000002"),
        parentId = nestedCustomId,
        name = "Builder Notes",
        assetType = 7,
        invType = 7,
        description = "UTF-8 instructions for skybox",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000002"),
    )
    private val trashedItem = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000003"),
        parentId = trashedSubfolderId,
        name = "Discarded Texture",
        assetType = 0,
        invType = 0,
        description = "",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000003"),
    )

    private fun sampleState(): InventoryState {
        val folders = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(texturesId, rootId, "Textures", 0, 1),
            InventoryFolder(notecardsId, rootId, "Notecards", 7, 1),
            InventoryFolder(landmarksId, rootId, "Landmarks", 3, 1),
            InventoryFolder(trashId, rootId, "Trash", 14, 1),
            InventoryFolder(customFolderId, rootId, "Builds", -1, 1),
            InventoryFolder(nestedCustomId, customFolderId, "Skyboxes", -1, 1),
            InventoryFolder(trashedSubfolderId, trashId, "Old Builds", -1, 1),
        ).associateBy { it.id }

        val items = mapOf(
            landmarksId to listOf(landmarkItem),
            nestedCustomId to listOf(notecardItem),
            trashedSubfolderId to listOf(trashedItem),
        )
        return InventoryState(
            rootId = rootId,
            folders = folders,
            items = items,
            loaded = setOf(rootId, landmarksId, nestedCustomId, trashedSubfolderId),
        )
    }

    @Test
    fun blankQueryShowsOnlyCurrentFolderWhileNonBlankSearchesAllLoadedFoldersAndItems() {
        val state = sampleState()

        val rootView = InventoryActionLogic.resolveVisibleEntries(state, rootId, "")
        assertFalse(rootView.isGlobalSearch)
        assertEquals(listOf("Builds", "Landmarks", "Notecards", "Textures", "Trash"), rootView.folders.map { it.name })
        assertTrue(rootView.items.isEmpty())

        // Searching "skybox" from root finds BOTH nested folder "Skyboxes" AND nested item matching description!
        val searchView = InventoryActionLogic.resolveVisibleEntries(state, rootId, "skybox")
        assertTrue(searchView.isGlobalSearch)
        assertEquals(listOf("Skyboxes"), searchView.folders.map { it.name })
        assertEquals(listOf("Builder Notes"), searchView.items.map { it.name })
        assertEquals("My Inventory / Builds / Skyboxes", state.folderBreadcrumb(nestedCustomId))
    }

    @Test
    fun primaryTapRoutesLandmarkAndNotecardToDedicatedModals() {
        assertEquals(
            InventoryPrimaryTapDecision.OPEN_LANDMARK_TELEPORT_CONFIRM,
            InventoryActionLogic.primaryTapDecision(landmarkItem),
        )
        assertEquals(
            InventoryPrimaryTapDecision.OPEN_NOTECARD_READER,
            InventoryActionLogic.primaryTapDecision(notecardItem),
        )
        assertEquals(
            InventoryPrimaryTapDecision.OPEN_TEXTURE_PREVIEW,
            InventoryActionLogic.primaryTapDecision(trashedItem),
        )
        val objectItem = trashedItem.copy(name = "Boxed Jacket", assetType = InventoryActionLogic.ASSET_OBJECT, invType = 6)
        assertEquals(
            InventoryPrimaryTapDecision.OPEN_ACTION_SHEET,
            InventoryActionLogic.primaryTapDecision(objectItem),
        )
        val scriptItem = trashedItem.copy(name = "Door Script", assetType = InventoryActionLogic.ASSET_SCRIPT, invType = 10)
        assertEquals(10, InventoryActionLogic.ASSET_SCRIPT)
        assertEquals("Script", InventoryActionLogic.assetTypeLabel(InventoryActionLogic.ASSET_SCRIPT))
        assertEquals(
            InventoryPrimaryTapDecision.OPEN_SCRIPT_EDITOR,
            InventoryActionLogic.primaryTapDecision(scriptItem),
        )
        val soundItem = trashedItem.copy(name = "Wind Chimes", assetType = InventoryActionLogic.ASSET_SOUND, invType = 1)
        assertEquals(
            InventoryPrimaryTapDecision.OPEN_SOUND_PREVIEW,
            InventoryActionLogic.primaryTapDecision(soundItem),
        )
        val animItem = trashedItem.copy(name = "Victory Dance", assetType = InventoryActionLogic.ASSET_ANIMATION, invType = 19)
        assertEquals(
            InventoryPrimaryTapDecision.OPEN_ANIMATION_PREVIEW,
            InventoryActionLogic.primaryTapDecision(animItem),
        )
    }

    @Test
    fun primaryTapRoutesNonTrashSoundsAndAnimationsToPreviewAndKeepsTrashInActionSheet() {
        val base = sampleState()
        val soundItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "Wind Chimes Ambient",
            description = "",
            assetId = UUID.randomUUID(),
            assetType = InventoryActionLogic.ASSET_SOUND,
            invType = 1,
            flags = 0,
        )
        val animItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "Victory Dance",
            description = "",
            assetId = UUID.randomUUID(),
            assetType = InventoryActionLogic.ASSET_ANIMATION,
            invType = 19,
            flags = 0,
        )
        val trashedSound = soundItem.copy(id = UUID.randomUUID(), parentId = trashId, name = "Old Sound")
        val trashedAnim = animItem.copy(id = UUID.randomUUID(), parentId = trashId, name = "Old Dance")
        val linkToSound = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "Wind Chimes Link",
            description = "",
            assetId = soundItem.id,
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 1,
            flags = 0,
        )
        val state = base.copy(
            items = base.items +
                (rootId to (base.items[rootId].orEmpty() + listOf(soundItem, animItem, linkToSound))) +
                (trashId to (base.items[trashId].orEmpty() + listOf(trashedSound, trashedAnim))),
        )

        assertEquals(InventoryPrimaryTapDecision.OPEN_SOUND_PREVIEW, InventoryActionLogic.primaryTapDecision(state, soundItem))
        assertEquals(InventoryPrimaryTapDecision.OPEN_ANIMATION_PREVIEW, InventoryActionLogic.primaryTapDecision(state, animItem))
        assertEquals(InventoryPrimaryTapDecision.OPEN_SOUND_PREVIEW, InventoryActionLogic.primaryTapDecision(state, linkToSound))
        assertEquals(InventoryPrimaryTapDecision.OPEN_ACTION_SHEET, InventoryActionLogic.primaryTapDecision(state, trashedSound))
        assertEquals(InventoryPrimaryTapDecision.OPEN_ACTION_SHEET, InventoryActionLogic.primaryTapDecision(state, trashedAnim))

        assertEquals("—", InventoryActionLogic.formatAudioDuration(0L))
        assertEquals("—", InventoryActionLogic.formatAudioDuration(-500L))
        assertEquals("0:01", InventoryActionLogic.formatAudioDuration(400L))
        assertEquals("0:06", InventoryActionLogic.formatAudioDuration(6_000L))
        assertEquals("1:05", InventoryActionLogic.formatAudioDuration(65_000L))
    }

    @Test
    fun protectedSystemFoldersCannotBeRenamedMovedOrDeleted() {
        val state = sampleState()

        for (id in listOf(rootId, texturesId, notecardsId, landmarksId)) {
            val caps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(state.folders[id]!!))
            assertTrue(caps.isProtectedSystemFolder)
            assertFalse(caps.canRename)
            assertFalse(caps.canMove)
            assertFalse(caps.canMoveToTrash)
            assertFalse(caps.canDeletePermanentlyWithConfirm)
            assertFalse(caps.canEmptyTrashWithConfirm)
        }

        val trashCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(state.folders[trashId]!!))
        assertTrue(trashCaps.isProtectedSystemFolder)
        assertTrue(trashCaps.isTrashRootFolder)
        assertTrue(trashCaps.canEmptyTrashWithConfirm)
        assertFalse(trashCaps.canRename)
        assertFalse(trashCaps.canMove)
        assertFalse(trashCaps.canDeletePermanentlyWithConfirm)
    }

    @Test
    fun outfitFoldersAreEditableWhileSystemOutfitContainersRemainProtected() {
        val currentOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000048")
        val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000047")
        val trashedOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000147")
        val base = sampleState()
        val state = base.copy(
            folders = base.folders + mapOf(
                currentOutfitId to InventoryFolder(currentOutfitId, rootId, "Current Outfit", 46, 1),
                myOutfitsId to InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
                outfitFolderId to InventoryFolder(outfitFolderId, myOutfitsId, "Evening Wear", 47, 1),
                trashedOutfitId to InventoryFolder(trashedOutfitId, trashId, "Old Outfit", 47, 1),
            ),
        )

        for (sysId in listOf(currentOutfitId, myOutfitsId)) {
            val caps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(state.folders[sysId]!!))
            assertTrue("System outfit container $sysId must stay protected", caps.isProtectedSystemFolder)
            assertFalse(caps.canRename)
            assertFalse(caps.canMove)
            assertFalse(caps.canMoveToTrash)
            assertFalse(caps.canDeletePermanentlyWithConfirm)
        }

        val activeOutfitCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(state.folders[outfitFolderId]!!))
        assertFalse("FT_OUTFIT (47) folder must not be protected", activeOutfitCaps.isProtectedSystemFolder)
        assertTrue(activeOutfitCaps.canRename)
        assertTrue(activeOutfitCaps.canMove)
        assertTrue(activeOutfitCaps.canMoveToTrash)
        assertFalse(activeOutfitCaps.canDeletePermanentlyWithConfirm)

        val trashedOutfitCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(state.folders[trashedOutfitId]!!))
        assertFalse(trashedOutfitCaps.isProtectedSystemFolder)
        assertTrue(trashedOutfitCaps.canRename)
        assertTrue(trashedOutfitCaps.canMove)
        assertFalse(trashedOutfitCaps.canMoveToTrash)
        assertTrue(trashedOutfitCaps.canDeletePermanentlyWithConfirm)
    }

    @Test
    fun itemsAndUserFoldersMoveToTrashFirstAndRequireTrashBeforePermanentDelete() {
        val state = sampleState()

        val activeFolderCaps = InventoryActionLogic.capabilitiesFor(
            state,
            InventoryTarget.Folder(state.folders[customFolderId]!!),
        )
        assertTrue(activeFolderCaps.canRename)
        assertTrue(activeFolderCaps.canMove)
        assertFalse("Folders do not support item copy", activeFolderCaps.canCopy)
        assertTrue(activeFolderCaps.canMoveToTrash)
        assertFalse("Active folder must move to Trash first", activeFolderCaps.canDeletePermanentlyWithConfirm)

        val trashedFolderCaps = InventoryActionLogic.capabilitiesFor(
            state,
            InventoryTarget.Folder(state.folders[trashedSubfolderId]!!),
        )
        assertFalse("Folder already in Trash should not offer Move to Trash", trashedFolderCaps.canMoveToTrash)
        assertFalse("Trashed folder cannot be copied", trashedFolderCaps.canCopy)
        assertTrue("Folder in Trash should allow confirmed permanent delete", trashedFolderCaps.canDeletePermanentlyWithConfirm)

        val activeItemCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(notecardItem))
        assertTrue(activeItemCaps.canRename)
        assertTrue(activeItemCaps.canMove)
        assertTrue("Active non-link item must support Copy to Folder", activeItemCaps.canCopy)
        assertTrue(activeItemCaps.canMoveToTrash)
        assertFalse("Active item must move to Trash first", activeItemCaps.canDeletePermanentlyWithConfirm)

        val trashedItemCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(trashedItem))
        assertFalse("Trashed item should not offer Copy to Folder", trashedItemCaps.canCopy)
        assertFalse(trashedItemCaps.canMoveToTrash)
        assertTrue(trashedItemCaps.canDeletePermanentlyWithConfirm)

        val linkItem = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000099"),
            parentId = customFolderId,
            name = "Notecard Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 7,
            description = "",
            assetId = notecardItem.id,
        )
        val linkItemCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(linkItem))
        assertFalse("Inventory links should not offer Copy to Folder", linkItemCaps.canCopy)
    }

    @Test
    fun eligibleMoveTargetsExcludeTrashAndSelfSubtree() {
        val state = sampleState()
        val targetsForBuilds = state.eligibleMoveTargets(movingFolderId = customFolderId).map { it.id }.toSet()

        assertTrue(rootId in targetsForBuilds)
        assertTrue(notecardsId in targetsForBuilds)
        assertFalse("Cannot move folder into itself", customFolderId in targetsForBuilds)
        assertFalse("Cannot move folder into its own descendant", nestedCustomId in targetsForBuilds)
        assertFalse("Move destination picker excludes Trash", trashId in targetsForBuilds)
        assertFalse("Move destination picker excludes subfolders inside Trash", trashedSubfolderId in targetsForBuilds)
    }

    @Test
    fun linkItemsResolveTypeLabelsWearabilityAndPrimaryTapTargets() {
        val state = sampleState()
        val loadedNotecardLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            parentId = customFolderId,
            name = "Builder Notes Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 7,
            description = "",
            assetId = notecardItem.id,
        )
        val unloadedClothLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000005"),
            parentId = customFolderId,
            name = "BoM Tattoo Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 18,
            description = "",
            assetId = UUID.fromString("90000000-0000-4000-8000-000000000005"),
            flags = 14,
        )
        val unloadedTextureLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000006"),
            parentId = customFolderId,
            name = "Unloaded Texture Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = UUID.fromString("90000000-0000-4000-8000-000000000006"),
        )

        assertEquals("Link", InventoryActionLogic.assetTypeLabel(InventoryActionLogic.ASSET_LINK))
        assertEquals("Folder link", InventoryActionLogic.assetTypeLabel(InventoryActionLogic.ASSET_LINK_FOLDER))
        assertEquals("Material", InventoryActionLogic.assetTypeLabel(InventoryActionLogic.ASSET_MATERIAL))
        assertEquals("Notecard link", InventoryActionLogic.assetTypeLabel(state, loadedNotecardLink))
        assertEquals("Clothing link", InventoryActionLogic.assetTypeLabel(state, unloadedClothLink))
        assertTrue(InventoryActionLogic.isWearableOrAttachable(state, unloadedClothLink))
        assertFalse(InventoryActionLogic.isWearableOrAttachable(state, loadedNotecardLink))
        assertEquals(
            InventoryPrimaryTapDecision.OPEN_NOTECARD_READER,
            InventoryActionLogic.primaryTapDecision(state, loadedNotecardLink),
        )
        assertEquals(
            InventoryPrimaryTapDecision.OPEN_ACTION_SHEET,
            InventoryActionLogic.primaryTapDecision(state, unloadedTextureLink),
        )
    }

    @Test
    fun meshAndLinkItemsClassifyWearableAttachableAndWornStatusCorrectly() {
        val meshItem = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000001"),
            parentId = customFolderId,
            name = "Cyber Visor Mesh",
            assetType = InventoryActionLogic.ASSET_MESH,
            invType = 22,
            description = "",
            assetId = UUID.fromString("50000000-0000-4000-8000-000000000001"),
        )
        val shirtItem = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000002"),
            parentId = customFolderId,
            name = "Bom Shirt",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            description = "",
            assetId = UUID.fromString("50000000-0000-4000-8000-000000000002"),
            flags = WearableType.SHIRT.code,
        )
        val loadedMeshLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000003"),
            parentId = nestedCustomId,
            name = "Cyber Visor Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 22,
            description = "",
            assetId = meshItem.id,
        )
        val unloadedMeshLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000004"),
            parentId = nestedCustomId,
            name = "Unloaded Mesh Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 22,
            description = "",
            assetId = UUID.fromString("90000000-0000-4000-8000-000000000049"),
        )
        val loadedShirtLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000005"),
            parentId = nestedCustomId,
            name = "Bom Shirt Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 18,
            description = "",
            assetId = shirtItem.id,
            flags = WearableType.SHIRT.code,
        )
        val unresolvedGenericLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000006"),
            parentId = nestedCustomId,
            name = "Unknown Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = -1,
            description = "",
            assetId = UUID.fromString("90000000-0000-4000-8000-000000000099"),
        )

        val base = sampleState()
        val state = base.copy(
            items = base.items + (customFolderId to listOf(meshItem, shirtItem)),
        )

        // Direct mesh item
        assertEquals("Mesh", InventoryActionLogic.assetTypeLabel(state, meshItem))
        assertTrue(InventoryActionLogic.isWearableOrAttachable(state, meshItem))
        assertTrue(InventoryActionLogic.isAttachableObject(state, meshItem))
        assertFalse(InventoryActionLogic.isWearable(state, meshItem))
        assertEquals(InventoryPrimaryTapDecision.OPEN_ACTION_SHEET, InventoryActionLogic.primaryTapDecision(state, meshItem))

        // Loaded mesh link
        assertEquals("Mesh link", InventoryActionLogic.assetTypeLabel(state, loadedMeshLink))
        assertTrue(InventoryActionLogic.isWearableOrAttachable(state, loadedMeshLink))
        assertTrue(InventoryActionLogic.isAttachableObject(state, loadedMeshLink))
        assertFalse(InventoryActionLogic.isWearable(state, loadedMeshLink))
        assertEquals(InventoryPrimaryTapDecision.OPEN_ACTION_SHEET, InventoryActionLogic.primaryTapDecision(state, loadedMeshLink))

        // Unloaded mesh link (resolved via invType == 22)
        assertEquals("Mesh link", InventoryActionLogic.assetTypeLabel(state, unloadedMeshLink))
        assertTrue(InventoryActionLogic.isWearableOrAttachable(state, unloadedMeshLink))
        assertTrue(InventoryActionLogic.isAttachableObject(state, unloadedMeshLink))
        assertFalse(InventoryActionLogic.isWearable(state, unloadedMeshLink))

        // Unresolved generic link
        assertEquals("Link", InventoryActionLogic.assetTypeLabel(state, unresolvedGenericLink))
        assertFalse(InventoryActionLogic.isWearableOrAttachable(state, unresolvedGenericLink))
        assertEquals(InventoryPrimaryTapDecision.OPEN_ACTION_SHEET, InventoryActionLogic.primaryTapDecision(state, unresolvedGenericLink))

        // Worn resolution via linkTargetId
        val wornShirt = WornWearable(WearableType.SHIRT, shirtItem.id, shirtItem.assetId!!, shirtItem.name)
        val wornMap = mapOf(WearableType.SHIRT to listOf(wornShirt))
        assertEquals(wornShirt, InventoryActionLogic.findWornWearable(state, shirtItem, wornMap))
        assertEquals(wornShirt, InventoryActionLogic.findWornWearable(state, loadedShirtLink, wornMap))
        assertNull(InventoryActionLogic.findWornWearable(state, meshItem, wornMap))
    }

    @Test
    fun encodeAttachmentPointAppliesAddFlagAndFormatOutfitActionResultDistinguishesAllErrors() {
        assertEquals(0x80, InventoryActionLogic.encodeAttachmentPoint(0, add = true))
        assertEquals(0, InventoryActionLogic.encodeAttachmentPoint(0, add = false))
        assertEquals(2 or 0x80, InventoryActionLogic.encodeAttachmentPoint(2, add = true))
        assertEquals(2, InventoryActionLogic.encodeAttachmentPoint(2, add = false))

        assertEquals(
            "Done",
            InventoryActionLogic.formatOutfitActionResult(OutfitActionResult.Success()) { "Done" },
        )
        assertTrue(
            InventoryActionLogic.formatOutfitActionResult(OutfitActionResult.NotConnected) { "ok" }
                .contains("Not connected", ignoreCase = true),
        )
        assertTrue(
            InventoryActionLogic.formatOutfitActionResult(OutfitActionResult.BlockedByRlva("Locked by RLVa")) { "ok" }
                .contains("RLVa"),
        )
        val mandatoryMsg = InventoryActionLogic.formatOutfitActionResult(
            OutfitActionResult.MandatoryBodyPart(WearableType.SHAPE),
        ) { "ok" }
        assertTrue(mandatoryMsg.contains("Shape", ignoreCase = true))
        assertFalse(mandatoryMsg.contains("RLVa", ignoreCase = true))

        val unsupportedMsg = InventoryActionLogic.formatOutfitActionResult(
            OutfitActionResult.UnsupportedItem(7, "Notecards cannot be worn."),
        ) { "ok" }
        assertEquals("Notecards cannot be worn.", unsupportedMsg)
        assertFalse(unsupportedMsg.contains("RLVa", ignoreCase = true))

        val notWornMsg = InventoryActionLogic.formatOutfitActionResult(
            OutfitActionResult.NotWorn("Shirt is not currently worn."),
        ) { "ok" }
        assertEquals("Shirt is not currently worn.", notWornMsg)

        assertEquals(
            "Network timeout",
            InventoryActionLogic.formatOutfitActionResult(OutfitActionResult.Failed("Network timeout")) { "ok" },
        )
    }

    @Test
    fun formatSaveOutfitResultDistinguishesSuccessPartialFailureTotalFailureAndDisconnected() {
        val folderId = UUID.randomUUID()
        assertEquals(
            "Saved outfit \"Night Look\" (35 items)",
            InventoryActionLogic.formatSaveOutfitResult(
                SaveOutfitResult.Success(folderId = folderId, outfitName = "Night Look", linkedItemCount = 35),
            ),
        )
        assertEquals(
            "Saved outfit \"Solo\" (1 item)",
            InventoryActionLogic.formatSaveOutfitResult(
                SaveOutfitResult.Success(folderId = folderId, outfitName = "Solo", linkedItemCount = 1),
            ),
        )
        val partialMsg = InventoryActionLogic.formatSaveOutfitResult(
            SaveOutfitResult.PartialFailure(
                folderId = folderId,
                outfitName = "Partial Look",
                linkedItemCount = 3,
                failedItemCount = 2,
                reason = "HTTP 403",
            ),
        )
        assertTrue(partialMsg.contains("Warning", ignoreCase = true))
        assertTrue(partialMsg.contains("3 linked"))
        assertTrue(partialMsg.contains("2 failed"))
        assertTrue(partialMsg.contains("HTTP 403"))

        assertEquals(
            "AIS HTTP POST failed",
            InventoryActionLogic.formatSaveOutfitResult(SaveOutfitResult.Failed("AIS HTTP POST failed", rolledBack = true)),
        )
        assertTrue(
            InventoryActionLogic.formatSaveOutfitResult(SaveOutfitResult.NotConnected)
                .contains("Not connected", ignoreCase = true),
        )
    }

    @Test
    fun recentViewFiltersByCutoffExcludesTrashAndSortsNewestFirst() {
        val jacket = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000001"),
            parentId = customFolderId,
            name = "Cyberpunk Moto Jacket",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            description = "Unpacked jacket",
            assetId = UUID.randomUUID(),
            creationDate = 1_765_010_000,
        )
        val boots = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000002"),
            parentId = customFolderId,
            name = "Alpha Boots",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            description = "Older boots",
            assetId = UUID.randomUUID(),
            creationDate = 1_765_001_000,
        )
        val freshLandmark = landmarkItem.copy(creationDate = 1_765_015_000)
        val freshTrashed = trashedItem.copy(creationDate = 1_765_099_999)
        val base = sampleState()
        val state = base.copy(
            items = mapOf(
                landmarksId to listOf(freshLandmark),
                customFolderId to listOf(boots, jacket),
                trashedSubfolderId to listOf(freshTrashed),
            ),
        )

        val recentAll = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "",
            viewMode = InventoryViewMode.RECENT,
            minCreationDateSec = 1_765_005_000,
            sortOrder = InventorySortOrder.NEWEST_FIRST,
        )
        assertTrue(recentAll.isRecentView)
        assertFalse(recentAll.isGlobalSearch)
        assertTrue(recentAll.folders.isEmpty())
        assertEquals(listOf("clubhub Arrival", "Cyberpunk Moto Jacket"), recentAll.items.map { it.name })
        assertTrue(recentAll.unloadedFolderCount > 0)

        val recentClothingOnly = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "",
            viewMode = InventoryViewMode.RECENT,
            selectedAssetTypes = setOf(InventoryActionLogic.ASSET_CLOTHING),
            minCreationDateSec = 1_765_000_000,
            sortOrder = InventorySortOrder.NEWEST_FIRST,
        )
        assertEquals(listOf("Cyberpunk Moto Jacket", "Alpha Boots"), recentClothingOnly.items.map { it.name })

        val recentClothingAlpha = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "",
            viewMode = InventoryViewMode.RECENT,
            selectedAssetTypes = setOf(InventoryActionLogic.ASSET_CLOTHING),
            minCreationDateSec = 1_765_000_000,
            sortOrder = InventorySortOrder.NAME_ASC,
        )
        assertEquals(listOf("Alpha Boots", "Cyberpunk Moto Jacket"), recentClothingAlpha.items.map { it.name })
    }

    @Test
    fun assetTypeFilterChipsFilterFolderAndGlobalSearchAndClearingRestoresFullList() {
        val folderLandmark = landmarkItem.copy(parentId = customFolderId, creationDate = 100)
        val folderNotecard = notecardItem.copy(parentId = customFolderId, creationDate = 300)
        val folderObject = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000010"),
            parentId = customFolderId,
            name = "A Boxed Outfit",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
            description = "Live venue prop",
            assetId = UUID.randomUUID(),
            creationDate = 200,
        )
        val base = sampleState()
        val state = base.copy(
            items = mapOf(
                customFolderId to listOf(folderLandmark, folderNotecard, folderObject),
            ),
        )

        // Single-type chip in current folder hides subfolders and filters to landmarks only
        val landmarksOnly = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = customFolderId,
            query = "",
            selectedAssetTypes = setOf(InventoryActionLogic.ASSET_LANDMARK),
        )
        assertTrue(landmarksOnly.folders.isEmpty())
        assertEquals(listOf("clubhub Arrival"), landmarksOnly.items.map { it.name })

        // Multi-type chip with Newest sort
        val landmarkOrNotecardNewest = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = customFolderId,
            query = "",
            selectedAssetTypes = setOf(InventoryActionLogic.ASSET_LANDMARK, InventoryActionLogic.ASSET_NOTECARD),
            sortOrder = InventorySortOrder.NEWEST_FIRST,
        )
        assertEquals(listOf("Builder Notes", "clubhub Arrival"), landmarkOrNotecardNewest.items.map { it.name })

        // Clearing chips restores subfolders and all items in A-Z order
        val restored = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = customFolderId,
            query = "",
            selectedAssetTypes = emptySet(),
            sortOrder = InventorySortOrder.NAME_ASC,
        )
        assertEquals(listOf("Skyboxes"), restored.folders.map { it.name })
        assertEquals(listOf("A Boxed Outfit", "Builder Notes", "clubhub Arrival"), restored.items.map { it.name })

        // Global search combined with type filter
        val searchLiveObjects = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "live",
            selectedAssetTypes = setOf(InventoryActionLogic.ASSET_OBJECT),
        )
        assertTrue(searchLiveObjects.isGlobalSearch)
        assertTrue(searchLiveObjects.folders.isEmpty())
        assertEquals(listOf("A Boxed Outfit"), searchLiveObjects.items.map { it.name })
    }

    @Test
    fun capabilitiesForEnforcesTransferPermissionExcludesLinksAndTrashAndFlagsNoCopy() {
        val state = sampleState()

        val transferableCopyable = notecardItem.copy(
            ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_TRANSFER,
        )
        val capsFull = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(transferableCopyable))
        assertTrue(capsFull.canShare)
        assertFalse(capsFull.requiresNoCopyTransferConfirm)

        val transferableNoCopy = notecardItem.copy(ownerMask = InventoryItem.PERM_TRANSFER)
        val capsNoCopy = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(transferableNoCopy))
        assertTrue(capsNoCopy.canShare)
        assertTrue(capsNoCopy.requiresNoCopyTransferConfirm)

        val noTransfer = notecardItem.copy(ownerMask = InventoryItem.PERM_COPY)
        val capsNoTransfer = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(noTransfer))
        assertFalse(capsNoTransfer.canShare)
        assertFalse(capsNoTransfer.requiresNoCopyTransferConfirm)

        val linkItem = transferableCopyable.copy(
            id = UUID.randomUUID(),
            assetType = InventoryActionLogic.ASSET_LINK,
        )
        val capsLink = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(linkItem))
        assertFalse(capsLink.canShare)

        val trashedCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(trashedItem))
        assertFalse(trashedCaps.canShare)

        val folderCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(state.folders[customFolderId]!!))
        assertTrue(folderCaps.canShare)
        assertFalse(folderCaps.requiresNoCopyTransferConfirm)
    }

    @Test
    fun recentTimeWindowsAndRelativeAgeFormattingBehavePredictably() {
        val now = 1_765_100_000L
        val login = 1_765_090_000L
        assertEquals(login.toInt(), RecentTimeWindow.SINCE_LOGIN.cutoffEpochSec(now, login))
        assertEquals(0, RecentTimeWindow.SINCE_LOGIN.cutoffEpochSec(now, null))
        assertEquals((now - 86_400L).toInt(), RecentTimeWindow.LAST_24H.cutoffEpochSec(now, login))
        assertEquals((now - 7L * 86_400L).toInt(), RecentTimeWindow.LAST_7D.cutoffEpochSec(now, login))
        assertEquals((now - 30L * 86_400L).toInt(), RecentTimeWindow.LAST_30D.cutoffEpochSec(now, login))

        assertNull(InventoryActionLogic.formatRelativeAge(0, now))
        assertEquals("Just now", InventoryActionLogic.formatRelativeAge((now - 30L).toInt(), now))
        assertEquals("15m ago", InventoryActionLogic.formatRelativeAge((now - 900L).toInt(), now))
        assertEquals("2h ago", InventoryActionLogic.formatRelativeAge((now - 7_200L).toInt(), now))
        assertEquals("3d ago", InventoryActionLogic.formatRelativeAge((now - 3L * 86_400L).toInt(), now))
    }

    @Test
    fun notecardSaveGuardRequiresDirtyBodyForEditAndNonBlankTitleForCreate() {
        // Existing notecard: cannot save until body actually changes
        assertFalse(
            InventoryActionLogic.canSaveNotecard(
                isCreate = false,
                title = "Welcome",
                body = "Hello world",
                initialBody = "Hello world",
                saving = false,
            ),
        )
        assertTrue(
            InventoryActionLogic.canSaveNotecard(
                isCreate = false,
                title = "Welcome",
                body = "Hello updated world",
                initialBody = "Hello world",
                saving = false,
            ),
        )
        // Disabled while saving
        assertFalse(
            InventoryActionLogic.canSaveNotecard(
                isCreate = false,
                title = "Welcome",
                body = "Hello updated world",
                initialBody = "Hello world",
                saving = true,
            ),
        )
        // New notecard: requires non-blank title (even if body is empty)
        assertFalse(
            InventoryActionLogic.canSaveNotecard(
                isCreate = true,
                title = "   ",
                body = "Draft text",
                initialBody = "",
                saving = false,
            ),
        )
        assertTrue(
            InventoryActionLogic.canSaveNotecard(
                isCreate = true,
                title = "New Note",
                body = "",
                initialBody = "",
                saving = false,
            ),
        )
    }

    @Test
    fun permissionSummaryAndGiveGatingReflectOwnerMask() {
        val noTransferJacket = InventoryItem(
            id = UUID.randomUUID(),
            parentId = customFolderId,
            name = "Cyber Jacket (Mesh)",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_MODIFY,
        )
        assertEquals("Copy · Modify · No Transfer", InventoryActionLogic.permissionSummary(noTransferJacket))
        assertFalse(InventoryActionLogic.canGiveItem(noTransferJacket))

        val transferableGift = noTransferJacket.copy(
            ownerMask = InventoryItem.PERM_TRANSFER,
        )
        assertEquals("No Copy · No Modify · Transfer", InventoryActionLogic.permissionSummary(transferableGift))
        assertTrue(InventoryActionLogic.canGiveItem(transferableGift))

        val linkItem = transferableGift.copy(assetType = InventoryActionLogic.ASSET_LINK)
        assertFalse("Links cannot be given directly", InventoryActionLogic.canGiveItem(linkItem))
    }

    @Test
    fun isItemAttachedChecksWornAttachmentIdsAndCofLinks() {
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val jacket = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000001"),
            parentId = customFolderId,
            name = "Cyber Jacket (Mesh)",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val cofLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000002"),
            parentId = cofId,
            name = "Cyber Jacket (Mesh)",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 6,
            description = "",
            assetId = jacket.id,
        )
        val baseState = sampleState()
        assertFalse(InventoryActionLogic.isItemAttached(jacket, baseState, emptySet()))
        assertTrue(InventoryActionLogic.isItemAttached(jacket, baseState, setOf(jacket.id)))

        val stateWithCof = baseState.copy(
            folders = baseState.folders + (cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1)),
            items = baseState.items + (cofId to listOf(cofLink)),
        )
        assertTrue(InventoryActionLogic.isItemAttached(jacket, stateWithCof, emptySet()))

        // Inventory link pointing to an attached mesh/object also reports attached
        val outfitLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000003"),
            parentId = nestedCustomId,
            name = "Cyber Jacket (Mesh) Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 6,
            description = "",
            assetId = jacket.id,
        )
        val stateWithDirectAndLink = baseState.copy(
            items = baseState.items + mapOf(
                customFolderId to listOf(jacket),
                nestedCustomId to listOf(outfitLink),
            ),
        )
        assertFalse(InventoryActionLogic.isItemAttached(outfitLink, stateWithDirectAndLink, emptySet()))
        assertTrue(InventoryActionLogic.isItemAttached(outfitLink, stateWithDirectAndLink, setOf(jacket.id)))
        assertTrue(InventoryActionLogic.isItemAttached(outfitLink, stateWithCof, emptySet()))
    }

    @Test
    fun wornTabIncludesLiveWornAttachmentIdsAndDeduplicatesAgainstWearablesAndCof() {
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val liveMeshJacket = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000011"),
            parentId = customFolderId,
            name = "Cyber Jacket (Mesh)",
            assetType = InventoryActionLogic.ASSET_MESH,
            invType = 22,
            description = "Attached mesh jacket",
            assetId = UUID.fromString("50000000-0000-4000-8000-000000000011"),
        )
        val cofHud = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000012"),
            parentId = customFolderId,
            name = "Neon Visor HUD",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
            description = "HUD attachment",
            assetId = UUID.fromString("50000000-0000-4000-8000-000000000012"),
        )
        val cofHudLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000013"),
            parentId = cofId,
            name = "Neon Visor HUD",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 6,
            description = "",
            assetId = cofHud.id,
        )
        val classicPants = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000014"),
            parentId = customFolderId,
            name = "Leather Pants",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            description = "",
            assetId = UUID.fromString("50000000-0000-4000-8000-000000000014"),
            flags = WearableType.PANTS.code,
        )
        val unwornObject = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000015"),
            parentId = customFolderId,
            name = "Backup Hair Rig",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
            description = "",
            assetId = UUID.fromString("50000000-0000-4000-8000-000000000015"),
        )

        val base = sampleState()
        val state = base.copy(
            folders = base.folders + (cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1)),
            items = base.items + mapOf(
                customFolderId to listOf(liveMeshJacket, cofHud, classicPants, unwornObject),
                cofId to listOf(cofHudLink),
            ),
            loaded = base.loaded + setOf(customFolderId, cofId),
        )
        val wornMap = mapOf(
            WearableType.PANTS to listOf(
                WornWearable(WearableType.PANTS, classicPants.id, classicPants.assetId!!, classicPants.name),
            ),
        )
        val unloadedAttachmentId = UUID.fromString("99999999-0000-4000-8000-000000000099")

        val wornView = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "",
            filter = InventoryFilterState(tab = InventoryTab.WORN),
            wornWearables = wornMap,
            wornAttachmentIds = setOf(liveMeshJacket.id, cofHud.id, unloadedAttachmentId),
        )
        assertEquals(
            listOf("Cyber Jacket (Mesh)", "Leather Pants", "Neon Visor HUD"),
            wornView.items.map { it.name },
        )
        assertFalse("Unworn items must not appear in Worn tab", wornView.items.any { it.id == unwornObject.id })

        // Filter chips still apply to live wornAttachmentIds
        val objectsOnly = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "",
            filter = InventoryFilterState(
                tab = InventoryTab.WORN,
                assetFilter = InventoryAssetFilter.OBJECTS,
            ),
            wornWearables = wornMap,
            wornAttachmentIds = setOf(liveMeshJacket.id, cofHud.id),
        )
        assertEquals(listOf("Cyber Jacket (Mesh)", "Neon Visor HUD"), objectsOnly.items.map { it.name })
    }

    @Test
    fun capabilitiesEnforceTransferNoCopyAndProtectedFolderGuards() {
        val state = sampleState()

        val copyTransItem = notecardItem.copy(
            ownerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER,
        )
        val noCopyTransItem = notecardItem.copy(
            ownerMask = InventoryPermissions.PERM_TRANSFER,
        )
        val noTransItem = notecardItem.copy(
            ownerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_MODIFY,
        )

        val copyTransCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(copyTransItem))
        assertTrue(copyTransCaps.canShare)
        assertFalse(copyTransCaps.requiresNoCopyTransferConfirm)
        assertTrue(copyTransCaps.canViewProperties)

        val noCopyTransCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(noCopyTransItem))
        assertTrue(noCopyTransCaps.canShare)
        assertTrue(noCopyTransCaps.requiresNoCopyTransferConfirm)

        val noTransCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(noTransItem))
        assertFalse("Non-transferable items must disable Share", noTransCaps.canShare)
        assertFalse(noTransCaps.requiresNoCopyTransferConfirm)
        assertTrue(noTransCaps.canViewProperties)

        val trashedCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(trashedItem))
        assertFalse("Items in Trash must not be shareable", trashedCaps.canShare)

        val userFolderCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(state.folders[customFolderId]!!))
        assertTrue("User folders can be shared", userFolderCaps.canShare)
        assertFalse(userFolderCaps.canViewProperties)

        val systemFolderCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(state.folders[landmarksId]!!))
        assertFalse("Protected system folders must never be shareable", systemFolderCaps.canShare)
    }

    @Test
    fun resolveVisibleEntriesSupportsRecentWornInboxTabsAndFilterChips() {
        val inboxId = UUID.fromString("00000000-0000-4000-8000-000000000050")
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")

        val olderJacket = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000001"),
            parentId = customFolderId,
            name = "Mesh Jacket - Onyx",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            description = "Dark jacket",
            assetId = UUID.fromString("50000000-0000-4000-8000-000000000001"),
            ownerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_MODIFY,
            creationDate = 1_700_000_100,
        )
        val newestGiftBox = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000002"),
            parentId = inboxId,
            name = "Summer Sneakers Box",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
            description = "Marketplace delivery",
            assetId = UUID.fromString("50000000-0000-4000-8000-000000000002"),
            ownerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER,
            creationDate = 1_700_000_500,
        )
        val cofJacketLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000003"),
            parentId = cofId,
            name = "Mesh Jacket - Onyx",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 18,
            description = "",
            assetId = olderJacket.id,
            creationDate = 1_700_000_600,
        )
        val cofAttachment = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000004"),
            parentId = cofId,
            name = "HUD Watch",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
            description = "Wrist attachment",
            assetId = UUID.fromString("50000000-0000-4000-8000-000000000004"),
            ownerMask = InventoryPermissions.PERM_COPY,
            creationDate = 1_700_000_200,
        )

        val base = sampleState()
        val state = base.copy(
            folders = base.folders + mapOf(
                inboxId to InventoryFolder(inboxId, rootId, "Received Items", 50, 1),
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            ),
            items = base.items + mapOf(
                customFolderId to listOf(olderJacket),
                inboxId to listOf(newestGiftBox),
                cofId to listOf(cofJacketLink, cofAttachment),
            ),
            loaded = base.loaded + setOf(customFolderId, inboxId, cofId),
        )

        // 1. Recent tab sorts by creationDate descending and excludes Trash & links
        val recentView = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "",
            filter = InventoryFilterState(tab = InventoryTab.RECENT),
        )
        assertTrue(recentView.folders.isEmpty())
        assertEquals("Summer Sneakers Box", recentView.items.first().name)
        assertEquals(listOf("Summer Sneakers Box", "HUD Watch", "Mesh Jacket - Onyx"), recentView.items.take(3).map { it.name })
        assertFalse("Trash items must be excluded from Recent", recentView.items.any { it.id == trashedItem.id })
        assertFalse("Link items must be excluded from Recent", recentView.items.any { it.id == cofJacketLink.id })

        // 2. Worn tab merges wornWearables + COF and deduplicates resolved links
        val wornMap = mapOf(
            WearableType.JACKET to listOf(
                WornWearable(
                    wearableType = WearableType.JACKET,
                    itemId = olderJacket.id,
                    assetId = olderJacket.assetId!!,
                ),
            ),
        )
        val wornView = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "",
            filter = InventoryFilterState(tab = InventoryTab.WORN),
            wornWearables = wornMap,
        )
        assertEquals(listOf("HUD Watch", "Mesh Jacket - Onyx"), wornView.items.map { it.name })

        // 3. Inbox tab loads Received Items (typeDefault == 50) directly
        val inboxView = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "",
            filter = InventoryFilterState(tab = InventoryTab.INBOX),
        )
        assertEquals(listOf("Summer Sneakers Box"), inboxView.items.map { it.name })

        // 4. Asset type + Permission filter chips work globally across folders
        val clothingNoTransFilter = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "",
            filter = InventoryFilterState(
                tab = InventoryTab.ALL,
                assetFilter = InventoryAssetFilter.CLOTHING,
                permissionFilters = setOf(InventoryPermissionFilter.TRANSFERABLE),
            ),
        )
        assertTrue("No clothing item is transferable", clothingNoTransFilter.items.isEmpty())

        val transferableObjects = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "",
            filter = InventoryFilterState(
                tab = InventoryTab.ALL,
                assetFilter = InventoryAssetFilter.OBJECTS,
                permissionFilters = setOf(InventoryPermissionFilter.TRANSFERABLE),
            ),
        )
        assertEquals(listOf("Summer Sneakers Box"), transferableObjects.items.map { it.name })
    }

    @Test
    fun meshItemsFolderLinksAndShapeLinksAreHandledConsistently() {
        val state = sampleState()
        val meshItem = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000010"),
            parentId = customFolderId,
            name = "Mesh Jacket",
            assetType = InventoryActionLogic.ASSET_MESH,
            invType = 22,
            description = "",
            assetId = UUID.fromString("90000000-0000-4000-8000-000000000010"),
        )
        val unloadedMeshLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000011"),
            parentId = customFolderId,
            name = "Mesh Jacket Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 22,
            description = "",
            assetId = UUID.fromString("90000000-0000-4000-8000-000000000011"),
        )
        val unloadedZeroFlagWearableLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000012"),
            parentId = customFolderId,
            name = "Avatar Wearable Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 18,
            description = "",
            assetId = UUID.fromString("90000000-0000-4000-8000-000000000012"),
            flags = 0,
        )
        val unloadedSkinLink = unloadedZeroFlagWearableLink.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000017"),
            name = "Avatar Skin Link",
            flags = WearableType.SKIN.code,
        )
        val loadedLandmarkLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000013"),
            parentId = customFolderId,
            name = "Landmark Shortcut",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 3,
            description = "",
            assetId = landmarkItem.id,
        )
        val loadedTextureLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000014"),
            parentId = customFolderId,
            name = "Texture Shortcut",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = trashedItem.id,
        )
        val validFolderLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000015"),
            parentId = customFolderId,
            name = "Skyboxes Shortcut",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = nestedCustomId,
        )
        val missingFolderLink = validFolderLink.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000016"),
            assetId = UUID.fromString("99999999-0000-4000-8000-000000000016"),
        )

        assertTrue(InventoryActionLogic.isWearableOrAttachable(state, meshItem))
        assertTrue(InventoryActionLogic.isWearableOrAttachable(state, unloadedMeshLink))
        assertTrue(InventoryActionLogic.isWearableOrAttachable(state, unloadedZeroFlagWearableLink))
        assertTrue(InventoryActionLogic.isWearableOrAttachable(state, unloadedSkinLink))
        assertEquals("Mesh", InventoryActionLogic.assetTypeLabel(state, meshItem))
        assertEquals("Mesh link", InventoryActionLogic.assetTypeLabel(state, unloadedMeshLink))
        assertEquals("Clothing link", InventoryActionLogic.assetTypeLabel(state, unloadedZeroFlagWearableLink))
        assertEquals("Body part link", InventoryActionLogic.assetTypeLabel(state, unloadedSkinLink))
        assertEquals("Folder link", InventoryActionLogic.assetTypeLabel(state, validFolderLink))

        assertEquals(
            InventoryPrimaryTapDecision.OPEN_LANDMARK_TELEPORT_CONFIRM,
            InventoryActionLogic.primaryTapDecision(state, loadedLandmarkLink),
        )
        assertEquals(
            InventoryPrimaryTapDecision.OPEN_TEXTURE_PREVIEW,
            InventoryActionLogic.primaryTapDecision(state, loadedTextureLink),
        )
        assertEquals(
            InventoryPrimaryTapDecision.OPEN_LINKED_FOLDER,
            InventoryActionLogic.primaryTapDecision(state, validFolderLink),
        )
        assertEquals(
            InventoryPrimaryTapDecision.OPEN_ACTION_SHEET,
            InventoryActionLogic.primaryTapDecision(state, missingFolderLink),
        )
    }

    @Test
    fun outfitScreensAndDialogsEnforceFocusCleanupInteractiveBomChipsAndTypedErrors() {
        fun readUiFile(name: String): String {
            val candidates = listOf(
                File("src/main/kotlin/app/linkpoint/viewer/ui/$name"),
                File("app/src/main/kotlin/app/linkpoint/viewer/ui/$name"),
            )
            return candidates.firstOrNull { it.exists() }?.readText()
                ?: error("Could not locate $name")
        }

        val dialogsSrc = readUiFile("OutfitBomDialogs.kt")
        assertTrue("Save/Rename dialogs must use worldTextInputFocus", dialogsSrc.contains(".worldTextInputFocus(host.worldInput)"))
        assertFalse("OutfitBomDialogs must not manually assign textInputFocused", dialogsSrc.contains("textInputFocused ="))
        assertFalse("BomWearablesStatusCard must not contain empty AssistChip onClick = {}", Regex("""AssistChip\s*\([^)]*onClick\s*=\s*\{\s*\}""").containsMatchIn(dialogsSrc))
        assertTrue("Shared AttachmentPointPickerDialog must exist", dialogsSrc.contains("fun AttachmentPointPickerDialog("))

        val outfitsSrc = readUiFile("OutfitsAppearanceScreen.kt")
        val outfitsComposablesSrc = outfitsSrc.substringAfter("fun OutfitsAppearanceScreen")
        assertFalse(
            "OutfitsAppearanceScreen composables must not hardcode Blocked by RLVa fallback",
            outfitsComposablesSrc.contains("\"Blocked by RLVa\""),
        )
        assertTrue("OutfitsAppearanceScreen must use wearOutfitFolderResult", outfitsComposablesSrc.contains("wearOutfitFolderResult("))
        assertTrue("OutfitsAppearanceScreen must wire BomWearablesStatusCard onTakeOffWearable", outfitsSrc.contains("onTakeOffWearable ="))

        val infoSrc = readUiFile("InfoScreens.kt")
        assertTrue("InfoScreens must use shared AttachmentPointPickerDialog", infoSrc.contains("AttachmentPointPickerDialog("))
        assertTrue("InfoScreens must use wearOutfitFolderResult", infoSrc.contains("wearOutfitFolderResult("))
        assertTrue("InfoScreens must use link-aware primaryTapDecision", infoSrc.contains("InventoryActionLogic.primaryTapDecision(inv, item)"))
    }

    @Test
    fun reconcileNavigationPathValidatesFullAncestryAcrossMovesDeletesAndOrphans() {
        val state = sampleState()
        val initialPath = listOf(customFolderId, nestedCustomId)

        // Valid chain is preserved verbatim
        assertEquals(initialPath, InventoryActionLogic.reconcileNavigationPath(state, initialPath))

        // Moving leaf folder under Notecards reconciles to its new ancestry
        val movedLeafState = state.copy(
            folders = state.folders + (nestedCustomId to state.folders[nestedCustomId]!!.copy(parentId = notecardsId)),
        )
        assertEquals(
            listOf(notecardsId, nestedCustomId),
            InventoryActionLogic.reconcileNavigationPath(movedLeafState, initialPath),
        )

        // Moving ancestor folder under Notecards reconciles full path
        val movedAncestorState = state.copy(
            folders = state.folders + (customFolderId to state.folders[customFolderId]!!.copy(parentId = notecardsId)),
        )
        assertEquals(
            listOf(notecardsId, customFolderId, nestedCustomId),
            InventoryActionLogic.reconcileNavigationPath(movedAncestorState, initialPath),
        )

        // Deleting leaf truncates to parent
        val deletedLeafState = state.copy(folders = state.folders - nestedCustomId)
        assertEquals(
            listOf(customFolderId),
            InventoryActionLogic.reconcileNavigationPath(deletedLeafState, initialPath),
        )

        // Deleting parent while leaf remains orphaned resets safely to root
        val orphanedLeafState = state.copy(folders = state.folders - customFolderId)
        assertEquals(
            emptyList<UUID>(),
            InventoryActionLogic.reconcileNavigationPath(orphanedLeafState, initialPath),
        )
    }

    @Test
    fun searchFiltersByAssetTypeAndExcludesTrashByDefault() {
        val state = sampleState()

        // Default search excludes Trash folders and Trash items
        val defaultFolderSearch = InventoryActionLogic.resolveVisibleEntries(state, rootId, "Builds")
        assertEquals(listOf("Builds"), defaultFolderSearch.folders.map { it.name })

        val defaultTrashItemSearch = InventoryActionLogic.resolveVisibleEntries(state, rootId, "Discarded")
        assertTrue(defaultTrashItemSearch.items.isEmpty())

        // Enabling includeTrash surfaces trashed folders and items
        val includeTrashFolderSearch = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "Builds",
            includeTrash = true,
        )
        assertEquals(listOf("Builds", "Old Builds"), includeTrashFolderSearch.folders.map { it.name })

        val includeTrashTextureSearch = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "Discarded",
            assetFilter = InventoryAssetFilter.TEXTURES,
            includeTrash = true,
        )
        assertTrue("Asset filter omits folders from results", includeTrashTextureSearch.folders.isEmpty())
        assertEquals(listOf("Discarded Texture"), includeTrashTextureSearch.items.map { it.name })

        // Non-matching asset filter hides notecard when filtering for landmarks
        val mismatchedFilter = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "Builder",
            assetFilter = InventoryAssetFilter.LANDMARKS,
        )
        assertTrue(mismatchedFilter.folders.isEmpty())
        assertTrue(mismatchedFilter.items.isEmpty())

        val matchingFilter = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "Builder",
            assetFilter = InventoryAssetFilter.NOTECARDS,
        )
        assertTrue(matchingFilter.folders.isEmpty())
        assertEquals(listOf("Builder Notes"), matchingFilter.items.map { it.name })
    }

    @Test
    fun trashSubtreeBlocksSubfolderCreationAndExposesLinkRestoreAndOutfitCapabilities() {
        val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000047")
        val outfitFolder = InventoryFolder(outfitFolderId, rootId, "Evening Wear", 47, 1)
        val base = sampleState()
        val state = base.copy(folders = base.folders + (outfitFolderId to outfitFolder))

        // Nested Trash subfolder blocks subfolder creation and offers Restore from Trash
        val trashedFolderCaps = InventoryActionLogic.capabilitiesFor(
            state,
            InventoryTarget.Folder(state.folders[trashedSubfolderId]!!),
        )
        assertFalse("Nested Trash folder must not allow creating subfolders", trashedFolderCaps.canCreateSubfolder)
        assertTrue("Nested Trash folder must offer Restore from Trash", trashedFolderCaps.canRestoreFromTrash)
        assertFalse(trashedFolderCaps.canCreateLink)

        // Trash root blocks subfolder creation and does not offer Restore
        val trashRootCaps = InventoryActionLogic.capabilitiesFor(
            state,
            InventoryTarget.Folder(state.folders[trashId]!!),
        )
        assertFalse(trashRootCaps.canCreateSubfolder)
        assertFalse(trashRootCaps.canRestoreFromTrash)

        // Custom outfit folder (typeDefault == 47) is mutable
        val outfitCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(outfitFolder))
        assertFalse(outfitCaps.isProtectedSystemFolder)
        assertTrue(outfitCaps.canRename)
        assertTrue(outfitCaps.canMove)
        assertTrue(outfitCaps.canMoveToTrash)
        assertTrue(outfitCaps.canCreateSubfolder)

        // Active item supports Copy and Create Link, not Restore
        val activeItemCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(notecardItem))
        assertTrue(activeItemCaps.canCopy)
        assertTrue(activeItemCaps.canCreateLink)
        assertFalse(activeItemCaps.canRestoreFromTrash)

        // Trashed item supports Restore, not Copy or Create Link
        val trashedItemCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(trashedItem))
        assertFalse(trashedItemCaps.canCopy)
        assertFalse(trashedItemCaps.canCreateLink)
        assertTrue(trashedItemCaps.canRestoreFromTrash)

        // Link item does not support Copy or Create Link
        val linkItem = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000088"),
            parentId = customFolderId,
            name = "Builder Notes Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 7,
            description = "",
            assetId = notecardItem.id,
        )
        val linkCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(linkItem))
        assertFalse(linkCaps.canCopy)
        assertFalse(linkCaps.canCreateLink)
        assertFalse(linkCaps.canRestoreFromTrash)
    }

    @Test
    fun selectionStateTransitionsEnterToggleSelectAllClearPruneAndExit() {
        val id1 = UUID.fromString("50000000-0000-4000-8000-000000000001")
        val id2 = UUID.fromString("50000000-0000-4000-8000-000000000002")
        val id3 = UUID.fromString("50000000-0000-4000-8000-000000000003")

        val initial = InventorySelectionState()
        assertFalse(initial.isMultiSelectMode)
        assertFalse(initial.hasSelection)
        assertEquals(0, initial.selectedCount)

        // Long-press enters multi-select with initial item selected
        val entered = initial.enterMultiSelect(id1)
        assertTrue(entered.isMultiSelectMode)
        assertEquals(setOf(id1), entered.selectedIds)

        // Toggle adds and removes items while staying in multi-select mode
        val added = entered.toggle(id2)
        assertEquals(setOf(id1, id2), added.selectedIds)
        val removed = added.toggle(id1)
        assertTrue(removed.isMultiSelectMode)
        assertEquals(setOf(id2), removed.selectedIds)

        // Select all adds all visible IDs
        val allSelected = removed.selectAll(listOf(id1, id2, id3))
        assertEquals(setOf(id1, id2, id3), allSelected.selectedIds)

        // Prune drops stale IDs that are no longer in inventory
        val pruned = allSelected.retainValid(setOf(id1, id3))
        assertEquals(setOf(id1, id3), pruned.selectedIds)

        // Clear keeps multi-select mode open with empty selection
        val cleared = pruned.clearSelection()
        assertTrue(cleared.isMultiSelectMode)
        assertFalse(cleared.hasSelection)

        // Exit turns off multi-select mode and clears selection
        val exited = allSelected.exitMultiSelect()
        assertFalse(exited.isMultiSelectMode)
        assertTrue(exited.selectedIds.isEmpty())
    }

    @Test
    fun bulkCapabilitiesComputeIntersectionForWearableDetachMoveTrashAndShare() {
        val shirt = InventoryItem(
            id = UUID.fromString("60000000-0000-4000-8000-000000000001"),
            parentId = customFolderId,
            name = "Bom Shirt",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            description = "",
            assetId = UUID.fromString("70000000-0000-4000-8000-000000000001"),
            flags = WearableType.SHIRT.code,
            ownerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER,
        )
        val meshVisor = InventoryItem(
            id = UUID.fromString("60000000-0000-4000-8000-000000000002"),
            parentId = customFolderId,
            name = "Cyber Visor",
            assetType = InventoryActionLogic.ASSET_MESH,
            invType = 22,
            description = "",
            assetId = UUID.fromString("70000000-0000-4000-8000-000000000002"),
            ownerMask = InventoryPermissions.PERM_TRANSFER, // no-copy transferable
        )
        val shape = InventoryItem(
            id = UUID.fromString("60000000-0000-4000-8000-000000000003"),
            parentId = customFolderId,
            name = "Avatar Shape",
            assetType = InventoryActionLogic.ASSET_BODY_PART,
            invType = 18,
            description = "",
            assetId = UUID.fromString("70000000-0000-4000-8000-000000000003"),
            flags = WearableType.SHAPE.code,
            ownerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_MODIFY,
        )
        val base = sampleState()
        val state = base.copy(
            items = base.items + (customFolderId to listOf(shirt, meshVisor, shape)),
        )

        // Empty selection disables all bulk actions
        val emptyCaps = InventoryActionLogic.bulkCapabilitiesFor(state, emptyList())
        assertFalse(emptyCaps.hasAnyAction)
        assertEquals(0, emptyCaps.selectedCount)

        // Two wearable/attachable transferable items (one no-copy)
        val wearAndShareCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = state,
            targets = listOf(InventoryTarget.Item(shirt), InventoryTarget.Item(meshVisor)),
        )
        assertEquals(2, wearAndShareCaps.selectedCount)
        assertTrue(wearAndShareCaps.canMove)
        assertTrue(wearAndShareCaps.canMoveToTrash)
        assertTrue(wearAndShareCaps.canWearOrAdd)
        assertFalse(wearAndShareCaps.canDetach)
        assertTrue(wearAndShareCaps.canShare)
        assertTrue(wearAndShareCaps.requiresNoCopyTransferConfirm)
        assertFalse(wearAndShareCaps.hasProtectedSelection)

        // Mixed selection (wearable + notecard): Move/Trash allowed, Wear/Add disallowed
        val mixedCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = state,
            targets = listOf(InventoryTarget.Item(shirt), InventoryTarget.Item(notecardItem)),
        )
        assertTrue(mixedCaps.canMove)
        assertTrue(mixedCaps.canMoveToTrash)
        assertFalse("Notecard prevents bulk Wear/Add", mixedCaps.canWearOrAdd)
        assertFalse(mixedCaps.canDetach)

        // Worn shirt + attached mesh visor: Detach is enabled
        val wornShirt = WornWearable(WearableType.SHIRT, shirt.id, shirt.assetId!!, shirt.name)
        val wornCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = state,
            targets = listOf(InventoryTarget.Item(shirt), InventoryTarget.Item(meshVisor)),
            wornWearables = mapOf(WearableType.SHIRT to listOf(wornShirt)),
            wornAttachmentIds = setOf(meshVisor.id),
        )
        assertTrue(wornCaps.canDetach)

        // Mandatory body part (Shape) cannot be detached even when worn, and non-transferable disables Share
        val wornShape = WornWearable(WearableType.SHAPE, shape.id, shape.assetId!!, shape.name)
        val shapeCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = state,
            targets = listOf(InventoryTarget.Item(shirt), InventoryTarget.Item(shape)),
            wornWearables = mapOf(
                WearableType.SHIRT to listOf(wornShirt),
                WearableType.SHAPE to listOf(wornShape),
            ),
        )
        assertFalse("Mandatory body part must block bulk Detach", shapeCaps.canDetach)
        assertFalse("Non-transferable item must block bulk Share", shapeCaps.canShare)

        // Items already in Trash cannot be moved to Trash, worn, or shared
        val trashedCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = state,
            targets = listOf(InventoryTarget.Item(trashedItem)),
        )
        assertFalse(trashedCaps.canMoveToTrash)
        assertFalse(trashedCaps.canWearOrAdd)
        assertFalse(trashedCaps.canShare)
        assertTrue(trashedCaps.canMove)
    }

    @Test
    fun bulkCapabilitiesGuardProtectedSystemFoldersTrashAndLostAndFoundRoots() {
        val lostAndFoundId = UUID.fromString("00000000-0000-4000-8000-000000000010")
        val base = sampleState()
        val state = base.copy(
            folders = base.folders + (
                lostAndFoundId to InventoryFolder(lostAndFoundId, rootId, "Lost And Found", 16, 1)
                ),
        )

        for (protectedId in listOf(rootId, texturesId, landmarksId, trashId, lostAndFoundId)) {
            val folder = state.folders[protectedId]!!
            assertTrue(
                "Folder ${folder.name} (typeDefault=${folder.typeDefault}) must be protected for bulk delete",
                InventoryActionLogic.isProtectedForBulkDelete(state, folder),
            )
            // Even when mixed with a normal user item, protected folder blocks Move, Trash, and Share
            val caps = InventoryActionLogic.bulkCapabilitiesFor(
                state = state,
                targets = listOf(InventoryTarget.Item(notecardItem), InventoryTarget.Folder(folder)),
            )
            assertTrue(caps.hasProtectedSelection)
            assertFalse("Protected folder ${folder.name} must block bulk Move", caps.canMove)
            assertFalse("Protected folder ${folder.name} must block bulk Delete to Trash", caps.canMoveToTrash)
            assertFalse("Protected folder ${folder.name} must block bulk Share", caps.canShare)
            assertFalse(caps.canWearOrAdd)
            assertFalse(caps.canDetach)
        }

        // Non-protected user folder + item allow bulk Move and bulk Delete to Trash
        val customFolder = state.folders[customFolderId]!!
        assertFalse(InventoryActionLogic.isProtectedForBulkDelete(state, customFolder))
        val userBulkCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = state,
            targets = listOf(InventoryTarget.Folder(customFolder), InventoryTarget.Item(notecardItem)),
        )
        assertFalse(userBulkCaps.hasProtectedSelection)
        assertTrue(userBulkCaps.canMove)
        assertTrue(userBulkCaps.canMoveToTrash)
        assertFalse("Folder selection disables Wear/Add", userBulkCaps.canWearOrAdd)
    }

    @Test
    fun eligibleBulkMoveTargetsExcludeTrashAndAllSelectedFolderSubtrees() {
        val state = sampleState()
        val customFolder = state.folders[customFolderId]!!
        val destinations = InventoryActionLogic.eligibleBulkMoveTargets(
            state = state,
            targets = listOf(InventoryTarget.Folder(customFolder), InventoryTarget.Item(landmarkItem)),
        ).map { it.id }.toSet()

        assertTrue(rootId in destinations)
        assertTrue(notecardsId in destinations)
        assertFalse("Cannot bulk-move folder into itself", customFolderId in destinations)
        assertFalse("Cannot bulk-move folder into descendant", nestedCustomId in destinations)
        assertFalse("Bulk move excludes Trash", trashId in destinations)
        assertFalse("Bulk move excludes Trash descendants", trashedSubfolderId in destinations)
    }

    @Test
    fun formatBulkActionSummaryReportsSuccessPartialFailureAndAllFailure() {
        assertEquals("Moved 1 item.", InventoryActionLogic.formatBulkActionSummary("Moved", succeeded = 1, failed = 0))
        assertEquals("Moved 4 items.", InventoryActionLogic.formatBulkActionSummary("Moved", succeeded = 4, failed = 0))
        assertEquals(
            "Moved to Trash 3 items (2 failed).",
            InventoryActionLogic.formatBulkActionSummary("Moved to Trash", succeeded = 3, failed = 2),
        )
        assertEquals("Failed for 1 item.", InventoryActionLogic.formatBulkActionSummary("Moved", succeeded = 0, failed = 1))
        assertEquals("Failed for 5 items.", InventoryActionLogic.formatBulkActionSummary("Moved", succeeded = 0, failed = 5))
        assertEquals("No items were changed.", InventoryActionLogic.formatBulkActionSummary("Moved", succeeded = 0, failed = 0))
    }

    @Test
    fun inventoryScreenWiresMultiSelectToolbarCheckboxesBulkBarConfirmDialogAndSnackbar() {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
        )
        val infoSrc = candidates.firstOrNull { it.exists() }?.readText()
            ?: error("Could not locate InfoScreens.kt")
        assertTrue("Must expose multi-select toggle", infoSrc.contains("inventory_multi_select_toggle"))
        assertTrue("Must expose Select All control", infoSrc.contains("inventory_multi_select_select_all"))
        assertTrue("Must expose Clear selection control", infoSrc.contains("inventory_multi_select_clear"))
        assertTrue("Must render skin-native checkbox indicator", infoSrc.contains("SkinCheckboxIndicator("))
        assertTrue("Must render contextual bulk action bar", infoSrc.contains("inventory_bulk_action_bar"))
        assertTrue("Must confirm destructive bulk delete once", infoSrc.contains("inventory_bulk_delete_dialog"))
        assertTrue("Must invoke bulk trash on ViewerSession", infoSrc.contains("trashInventoryTargetsBulkAsync("))
        assertTrue("Must invoke bulk move on ViewerSession", infoSrc.contains("moveInventoryTargetsBulkAsync("))
        assertTrue("Must invoke bulk wear/add on ViewerSession", infoSrc.contains("wearOrAddItemsBulkAsync("))
        assertTrue("Must invoke bulk detach on ViewerSession", infoSrc.contains("detachItemsBulkAsync("))
        assertTrue("Must invoke bulk share on ViewerSession", infoSrc.contains("shareInventoryTargetsBulkAsync("))
        assertTrue("Must invoke bulk restore on ViewerSession", infoSrc.contains("restoreInventoryTargetsBulkAsync("))
        assertTrue("Must invoke bulk permanent delete on ViewerSession", infoSrc.contains("deleteInventoryTargetsPermanentlyBulkAsync("))
        assertTrue("Must expose bulk restore button", infoSrc.contains("inventory_bulk_restore"))
        assertTrue("Must expose bulk delete permanently button", infoSrc.contains("inventory_bulk_delete_permanently"))
        assertTrue("Must confirm destructive bulk permanent delete once", infoSrc.contains("inventory_bulk_permanent_delete_dialog"))
        assertTrue("Must surface bulk error details banner", infoSrc.contains("inventory_bulk_error_banner"))
        assertTrue("Must show completion snackbar summary", infoSrc.contains("formatBulkActionSummary("))
    }

    @Test
    fun settingsFilterMatchesSettingsAssetsAndUnwrapsAtLinkItems() {
        val settingsFolderId = UUID.fromString("00000000-0000-4000-8000-000000000056")
        val skyItem = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000056"),
            parentId = settingsFolderId,
            name = "Alpine Sunset Sky",
            assetType = InventoryActionLogic.ASSET_SETTINGS,
            invType = 25,
            description = "Warm sunset sky",
            assetId = UUID.fromString("20000000-0000-4000-8000-000000000056"),
            flags = 0,
        )
        val waterLink = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000057"),
            parentId = customFolderId,
            name = "Favorite Sky Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 25,
            description = "Link to Alpine Sunset Sky",
            assetId = skyItem.id,
        )
        val dayCycleItem = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000058"),
            parentId = settingsFolderId,
            name = "Full Day Cycle",
            assetType = InventoryActionLogic.ASSET_SETTINGS,
            invType = 25,
            description = "4-phase cycle",
            assetId = UUID.fromString("20000000-0000-4000-8000-000000000058"),
            flags = 2,
        )
        val base = sampleState()
        val state = base.copy(
            folders = base.folders + (settingsFolderId to InventoryFolder(settingsFolderId, rootId, "Settings", 56, 1)),
            items = base.items +
                (settingsFolderId to listOf(skyItem, dayCycleItem)) +
                (customFolderId to listOf(waterLink)),
            loaded = base.loaded + settingsFolderId + customFolderId,
        )

        assertTrue(
            "ASSET_TYPE_FILTER_CHIPS must include Settings (56)",
            InventoryActionLogic.ASSET_TYPE_FILTER_CHIPS.any { it.assetType == InventoryActionLogic.ASSET_SETTINGS },
        )
        assertEquals(setOf(InventoryActionLogic.ASSET_SETTINGS), InventoryAssetFilter.SETTINGS.assetTypes)

        val filter = InventoryFilterState(tab = InventoryTab.ALL, assetFilter = InventoryAssetFilter.SETTINGS)
        assertTrue(InventoryActionLogic.matchesFilters(state, skyItem, "", filter))
        assertTrue(InventoryActionLogic.matchesFilters(state, waterLink, "", filter))
        assertFalse(InventoryActionLogic.matchesFilters(state, landmarkItem, "", filter))

        val visible = InventoryActionLogic.resolveVisibleEntries(state, rootId, "", filter)
        assertEquals(
            listOf("Alpine Sunset Sky", "Favorite Sky Link", "Full Day Cycle"),
            visible.items.map { it.name },
        )

        val collected = InventoryActionLogic.collectSettingsItems(state, query = "alpine")
        assertEquals(listOf("Alpine Sunset Sky", "Favorite Sky Link"), collected.map { it.name })

        assertEquals(app.linkpoint.core.env.EnvironmentSettingsKind.SKY, InventoryActionLogic.inferSettingsKind(skyItem))
        assertEquals(app.linkpoint.core.env.EnvironmentSettingsKind.DAY_CYCLE, InventoryActionLogic.inferSettingsKind(dayCycleItem))
        assertEquals(
            app.linkpoint.core.env.EnvironmentSettingsKind.WATER,
            InventoryActionLogic.inferSettingsKind(skyItem.copy(flags = 1)),
        )
    }

    @Test
    fun folderCapabilitiesInspectLoadedSubtreeForShareabilityAndNoCopyConfirm() {
        val noTransferNested = InventoryItem(
            id = UUID.fromString("61000000-0000-4000-8000-000000000001"),
            parentId = nestedCustomId,
            name = "Locked Object",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryPermissions.PERM_COPY,
        )
        val noCopyNested = InventoryItem(
            id = UUID.fromString("61000000-0000-4000-8000-000000000002"),
            parentId = nestedCustomId,
            name = "Rare Ticket",
            assetType = InventoryActionLogic.ASSET_NOTECARD,
            invType = 7,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryPermissions.PERM_TRANSFER,
        )
        val linkNested = InventoryItem(
            id = UUID.fromString("61000000-0000-4000-8000-000000000003"),
            parentId = nestedCustomId,
            name = "Shirt Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER,
        )
        val copyTransNested = InventoryItem(
            id = UUID.fromString("61000000-0000-4000-8000-000000000004"),
            parentId = nestedCustomId,
            name = "Shareable Note",
            assetType = InventoryActionLogic.ASSET_NOTECARD,
            invType = 7,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER,
        )
        val base = sampleState()
        val customFolder = base.folders[customFolderId]!!

        val blockedNoTransfer = InventoryActionLogic.capabilitiesFor(
            state = base.copy(items = base.items + (nestedCustomId to listOf(noTransferNested))),
            target = InventoryTarget.Folder(customFolder),
        )
        assertFalse("Folder with non-transferable nested item must block share", blockedNoTransfer.canShare)
        assertFalse(blockedNoTransfer.requiresNoCopyTransferConfirm)

        val blockedLink = InventoryActionLogic.capabilitiesFor(
            state = base.copy(items = base.items + (nestedCustomId to listOf(linkNested))),
            target = InventoryTarget.Folder(customFolder),
        )
        assertFalse("Folder with inventory link must block share", blockedLink.canShare)
        assertFalse(blockedLink.requiresNoCopyTransferConfirm)

        val noCopyState = base.copy(items = base.items + (nestedCustomId to listOf(copyTransNested, noCopyNested)))
        val noCopyCaps = InventoryActionLogic.capabilitiesFor(
            state = noCopyState,
            target = InventoryTarget.Folder(customFolder),
        )
        assertTrue("Folder with transferable no-copy item can share", noCopyCaps.canShare)
        assertTrue("Folder with no-copy nested item must require no-copy confirm", noCopyCaps.requiresNoCopyTransferConfirm)

        val bulkFolderNoCopyCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = noCopyState,
            targets = listOf(InventoryTarget.Folder(customFolder)),
        )
        assertTrue(bulkFolderNoCopyCaps.canShare)
        assertTrue(bulkFolderNoCopyCaps.requiresNoCopyTransferConfirm)

        val copyableCaps = InventoryActionLogic.capabilitiesFor(
            state = base.copy(items = base.items + (nestedCustomId to listOf(copyTransNested))),
            target = InventoryTarget.Folder(customFolder),
        )
        assertTrue(copyableCaps.canShare)
        assertFalse(copyableCaps.requiresNoCopyTransferConfirm)
    }

    @Test
    fun bulkCapabilitiesExposeRestoreAndPermanentDeleteForTrashSelections() {
        val state = sampleState()
        val trashedFolder = state.folders[trashedSubfolderId]!!

        val trashCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = state,
            targets = listOf(InventoryTarget.Folder(trashedFolder), InventoryTarget.Item(trashedItem)),
        )
        assertTrue(trashCaps.canRestoreFromTrash)
        assertTrue(trashCaps.canDeletePermanently)
        assertFalse(trashCaps.canMoveToTrash)
        assertTrue(trashCaps.hasAnyAction)

        val mixedCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = state,
            targets = listOf(InventoryTarget.Item(trashedItem), InventoryTarget.Item(notecardItem)),
        )
        assertFalse(mixedCaps.canRestoreFromTrash)
        assertFalse(mixedCaps.canDeletePermanently)
        assertFalse(mixedCaps.canMoveToTrash)

        val trashRoot = state.folders[trashId]!!
        val protectedCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = state,
            targets = listOf(InventoryTarget.Folder(trashRoot)),
        )
        assertFalse(protectedCaps.canRestoreFromTrash)
        assertFalse(protectedCaps.canDeletePermanently)
        assertFalse(protectedCaps.hasAnyAction)
    }

    @Test
    fun selectAllReplacesPreviousOffScreenSelection() {
        val hiddenId = UUID.fromString("62000000-0000-4000-8000-000000000001")
        val visibleId = UUID.fromString("62000000-0000-4000-8000-000000000002")
        val state = InventorySelectionState().enterMultiSelect(hiddenId)
        val replaced = state.selectAll(listOf(visibleId))
        assertEquals(setOf(visibleId), replaced.selectedIds)
    }

    @Test
    fun globalSearchReturnsAtLinkItemsMatchingOnlyResolvedTargetNameOrDescription() {
        val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000047")
        val landmarkLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000101"),
            parentId = outfitFolderId,
            name = "Favorite Shortcut",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 3,
            description = "",
            assetId = landmarkItem.id,
        )
        val base = sampleState()
        val state = base.copy(
            folders = base.folders + (outfitFolderId to InventoryFolder(outfitFolderId, rootId, "Favorites", 47, 1)),
            items = base.items + (outfitFolderId to listOf(landmarkLink)),
            loaded = base.loaded + outfitFolderId,
        )

        // Query matches only resolved target name ("clubhub")
        val byTargetName = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "clubhub",
            filter = InventoryFilterState(tab = InventoryTab.ALL, assetFilter = InventoryAssetFilter.LANDMARKS),
        )
        assertTrue(byTargetName.isGlobalSearch)
        assertTrue(
            "Global search must include AT_LINK whose resolved target name matches query",
            landmarkLink.id in byTargetName.items.map { it.id },
        )

        // Query matches only resolved target description ("Live music venue")
        val byTargetDesc = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "Live music",
            filter = InventoryFilterState(tab = InventoryTab.ALL),
        )
        assertTrue(byTargetDesc.isGlobalSearch)
        assertTrue(
            "Global search must include AT_LINK whose resolved target description matches query",
            landmarkLink.id in byTargetDesc.items.map { it.id },
        )
    }

    @Test
    fun capabilitiesForEnforcesCopyPermissionAndItemUseTrashGuardrail() {
        val state = sampleState()

        val copyableActive = notecardItem.copy(ownerMask = InventoryPermissions.PERM_COPY)
        val copyableCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(copyableActive))
        assertTrue("Copyable active non-link item must allow copy", copyableCaps.canCopy)
        assertTrue("Active item must allow active item actions", copyableCaps.canUseItemActions)

        val noCopyActive = notecardItem.copy(ownerMask = InventoryPermissions.PERM_MODIFY or InventoryPermissions.PERM_TRANSFER)
        val noCopyCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(noCopyActive))
        assertFalse("No-copy item must not allow Copy to Folder", noCopyCaps.canCopy)
        assertTrue("Active no-copy item still allows active item actions", noCopyCaps.canUseItemActions)

        val trashedCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(trashedItem))
        assertFalse("Trashed item must not allow Copy to Folder", trashedCaps.canCopy)
        assertFalse("Trashed item must block active item actions", trashedCaps.canUseItemActions)
        assertTrue("Trashed item keeps Restore from Trash", trashedCaps.canRestoreFromTrash)
        assertTrue("Trashed item keeps Properties", trashedCaps.canViewProperties)
        assertTrue("Trashed item keeps permanent delete", trashedCaps.canDeletePermanentlyWithConfirm)

        val folderCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(state.folders[customFolderId]!!))
        assertFalse("Folders do not expose item-use actions", folderCaps.canUseItemActions)
    }

    @Test
    fun primaryTapDecisionRoutesTrashedItemsToActionSheet() {
        val state = sampleState()
        val trashedLandmark = landmarkItem.copy(parentId = trashId)
        val trashedNotecard = notecardItem.copy(parentId = trashedSubfolderId)
        val trashedScript = notecardItem.copy(
            id = UUID.randomUUID(),
            parentId = trashedSubfolderId,
            name = "Trashed Script",
            assetType = InventoryActionLogic.ASSET_SCRIPT,
            invType = 10,
        )
        val trashedFolderLink = InventoryItem(
            id = UUID.randomUUID(),
            parentId = trashId,
            name = "Trashed Folder Link",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = customFolderId,
        )

        assertEquals(InventoryPrimaryTapDecision.OPEN_ACTION_SHEET, InventoryActionLogic.primaryTapDecision(state, trashedLandmark))
        assertEquals(InventoryPrimaryTapDecision.OPEN_ACTION_SHEET, InventoryActionLogic.primaryTapDecision(state, trashedNotecard))
        assertEquals(InventoryPrimaryTapDecision.OPEN_ACTION_SHEET, InventoryActionLogic.primaryTapDecision(state, trashedItem))
        assertEquals(InventoryPrimaryTapDecision.OPEN_ACTION_SHEET, InventoryActionLogic.primaryTapDecision(state, trashedScript))
        assertEquals(InventoryPrimaryTapDecision.OPEN_ACTION_SHEET, InventoryActionLogic.primaryTapDecision(state, trashedFolderLink))
    }

    @Test
    fun eligibleMoveTargetsAndBulkMoveTargetsExcludeCurrentOutfitAndItsSubtree() {
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val cofChildId = UUID.fromString("00000000-0000-4000-8000-000000000146")
        val base = sampleState()
        val state = base.copy(
            folders = base.folders + mapOf(
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                cofChildId to InventoryFolder(cofChildId, cofId, "COF Subfolder", -1, 1),
            ),
        )

        val singleTargets = state.eligibleMoveTargets().map { it.id }.toSet()
        assertFalse("Current Outfit must be excluded from move/copy/link targets", cofId in singleTargets)
        assertFalse("Current Outfit descendants must be excluded from move/copy/link targets", cofChildId in singleTargets)
        assertTrue(customFolderId in singleTargets)

        val bulkTargets = InventoryActionLogic.eligibleBulkMoveTargets(
            state = state,
            targets = listOf(InventoryTarget.Item(landmarkItem)),
        ).map { it.id }.toSet()
        assertFalse("Current Outfit must be excluded from bulk move targets", cofId in bulkTargets)
        assertFalse("Current Outfit descendants must be excluded from bulk move targets", cofChildId in bulkTargets)
    }

    @Test
    fun inventoryActionBottomSheetGatesActiveActionsOnCanUseItemActionsAndPreservesCleanupActions() {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
        )
        val infoSrc = candidates.firstOrNull { it.exists() }?.readText()
            ?: error("Could not locate InfoScreens.kt")
        val sheetSrc = infoSrc.substringAfter("private fun InventoryActionBottomSheet(")

        assertTrue("Action sheet must gate active item actions on caps.canUseItemActions", sheetSrc.contains("if (caps.canUseItemActions)"))
        assertTrue("Action sheet must keep Detach accessible when attached", sheetSrc.contains("if (caps.canUseItemActions || isAttachedItem)"))
        assertTrue("Action sheet must keep Deactivate Gesture accessible when active", sheetSrc.contains("if (caps.canUseItemActions || isActiveGesture)"))
        assertTrue("Action sheet must gate Unpack Box on caps.canUseItemActions", sheetSrc.contains("if (caps.canUseItemActions && inv.effectiveAssetType(item) == InventoryActionLogic.ASSET_OBJECT)"))
    }

    @Test
    fun isItemAttachedRejectsNonAttachableCofWearablesAndFolderLinks() {
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000047")
        val shape = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000010"),
            parentId = customFolderId,
            name = "Base Shape",
            assetType = InventoryActionLogic.ASSET_BODY_PART,
            invType = 18,
            description = "",
            assetId = UUID.randomUUID(),
            flags = WearableType.SHAPE.code,
        )
        val shirt = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000011"),
            parentId = customFolderId,
            name = "Studio Tee",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            description = "",
            assetId = UUID.randomUUID(),
            flags = WearableType.SHIRT.code,
        )
        val shapeCofLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000012"),
            parentId = cofId,
            name = "Base Shape",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 18,
            description = "",
            assetId = shape.id,
            flags = WearableType.SHAPE.code,
        )
        val shirtCofLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000013"),
            parentId = cofId,
            name = "Studio Tee",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 18,
            description = "",
            assetId = shirt.id,
            flags = WearableType.SHIRT.code,
        )
        val baseOutfitFolderLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000014"),
            parentId = cofId,
            name = "Everyday Outfit",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = outfitFolderId,
        )
        val unloadedMeshLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000015"),
            parentId = cofId,
            name = "Unloaded Mesh HUD",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 22,
            description = "",
            assetId = UUID.fromString("40000000-0000-4000-8000-000000000099"),
        )

        val base = sampleState()
        val state = base.copy(
            folders = base.folders + mapOf(
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                outfitFolderId to InventoryFolder(outfitFolderId, rootId, "Everyday Outfit", 47, 1),
            ),
            items = base.items + mapOf(
                customFolderId to listOf(shape, shirt),
                cofId to listOf(shapeCofLink, shirtCofLink, baseOutfitFolderLink, unloadedMeshLink),
            ),
        )

        assertFalse("Body part in COF must not be treated as attached object", InventoryActionLogic.isItemAttached(shape, state, emptySet()))
        assertFalse("Body part COF link must not be treated as attached object", InventoryActionLogic.isItemAttached(shapeCofLink, state, emptySet()))
        assertFalse("Clothing in COF must not be treated as attached object", InventoryActionLogic.isItemAttached(shirt, state, emptySet()))
        assertFalse("Clothing COF link must not be treated as attached object", InventoryActionLogic.isItemAttached(shirtCofLink, state, emptySet()))
        assertFalse("Folder link in COF must not be treated as attached object", InventoryActionLogic.isItemAttached(baseOutfitFolderLink, state, emptySet()))
        assertFalse(
            "Body part must not be treated as attached even if its ID appears in wornAttachmentIds",
            InventoryActionLogic.isItemAttached(shape, state, setOf(shape.id)),
        )
        assertTrue(
            "Unloaded mesh AT_LINK in COF must still be classified as attached via invType fallback",
            InventoryActionLogic.isItemAttached(unloadedMeshLink, state, emptySet()),
        )
    }

    @Test
    fun bulkCapabilitiesForBlocksDetachOnCofBodyPartsAndFolderLinks() {
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000047")
        val shape = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000020"),
            parentId = customFolderId,
            name = "Base Shape",
            assetType = InventoryActionLogic.ASSET_BODY_PART,
            invType = 18,
            description = "",
            assetId = UUID.randomUUID(),
            flags = WearableType.SHAPE.code,
        )
        val shirt = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000021"),
            parentId = customFolderId,
            name = "Studio Tee",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            description = "",
            assetId = UUID.randomUUID(),
            flags = WearableType.SHIRT.code,
        )
        val visor = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000022"),
            parentId = customFolderId,
            name = "Cyber Visor",
            assetType = InventoryActionLogic.ASSET_MESH,
            invType = 22,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val shapeCofLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000023"),
            parentId = cofId,
            name = "Base Shape",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 18,
            description = "",
            assetId = shape.id,
            flags = WearableType.SHAPE.code,
        )
        val shirtCofLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000024"),
            parentId = cofId,
            name = "Studio Tee",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 18,
            description = "",
            assetId = shirt.id,
            flags = WearableType.SHIRT.code,
        )
        val visorCofLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000025"),
            parentId = cofId,
            name = "Cyber Visor",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 22,
            description = "",
            assetId = visor.id,
        )
        val baseOutfitFolderLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000026"),
            parentId = cofId,
            name = "Everyday Outfit",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = outfitFolderId,
        )

        val base = sampleState()
        val state = base.copy(
            folders = base.folders + mapOf(
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                outfitFolderId to InventoryFolder(outfitFolderId, rootId, "Everyday Outfit", 47, 1),
            ),
            items = base.items + mapOf(
                customFolderId to listOf(shape, shirt, visor),
                cofId to listOf(shapeCofLink, shirtCofLink, visorCofLink, baseOutfitFolderLink),
            ),
        )
        val wornWearables = mapOf(
            WearableType.SHAPE to listOf(WornWearable(WearableType.SHAPE, shape.id, shape.assetId!!, shape.name)),
            WearableType.SHIRT to listOf(WornWearable(WearableType.SHIRT, shirt.id, shirt.assetId!!, shirt.name)),
        )

        val detachableCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = state,
            targets = listOf(InventoryTarget.Item(shirt), InventoryTarget.Item(visor)),
            wornWearables = wornWearables,
        )
        assertTrue("Worn clothing and COF-linked mesh attachment must allow bulk Detach", detachableCaps.canDetach)

        val withCofBodyPartCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = state,
            targets = listOf(InventoryTarget.Item(shirt), InventoryTarget.Item(shape)),
            wornWearables = wornWearables,
        )
        assertFalse("COF-linked mandatory body part must block bulk Detach", withCofBodyPartCaps.canDetach)

        val withCofFolderLinkCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = state,
            targets = listOf(InventoryTarget.Item(shirt), InventoryTarget.Item(baseOutfitFolderLink)),
            wornWearables = wornWearables,
        )
        assertFalse("COF folder link must block bulk Detach", withCofFolderLinkCaps.canDetach)
    }

    @Test
    fun wornTabExcludesFolderLinksFromCurrentOutfitFolder() {
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000047")
        val jacket = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000030"),
            parentId = customFolderId,
            name = "Mesh Jacket",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val jacketCofLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000031"),
            parentId = cofId,
            name = "Mesh Jacket",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 6,
            description = "",
            assetId = jacket.id,
        )
        val baseOutfitFolderLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000032"),
            parentId = cofId,
            name = "Base Outfit",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = outfitFolderId,
        )

        val base = sampleState()
        val state = base.copy(
            folders = base.folders + mapOf(
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                outfitFolderId to InventoryFolder(outfitFolderId, rootId, "Base Outfit", 47, 1),
            ),
            items = base.items + mapOf(
                customFolderId to listOf(jacket),
                cofId to listOf(jacketCofLink, baseOutfitFolderLink),
            ),
        )

        val visible = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "",
            filter = InventoryFilterState(tab = InventoryTab.WORN),
        )

        assertEquals(listOf(jacket.id), visible.items.map { it.id })
        assertFalse(
            "Worn tab must exclude ASSET_LINK_FOLDER entries from Current Outfit",
            visible.items.any { it.assetType == InventoryActionLogic.ASSET_LINK_FOLDER },
        )
    }

    @Test
    fun inventoryScreenWiresFolderLinkNavigationAndOutfitActions() {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
        )
        val infoSrc = candidates.firstOrNull { it.exists() }?.readText()
            ?: error("Could not locate InfoScreens.kt")
        val openLinkedBlock = infoSrc.substringAfter("InventoryPrimaryTapDecision.OPEN_LINKED_FOLDER -> {")
            .substringBefore("InventoryPrimaryTapDecision.OPEN_SCRIPT_EDITOR")
        assertTrue("OPEN_LINKED_FOLDER must clear active filters", openLinkedBlock.contains("clearSearchAndFilters()"))
        assertTrue(
            "OPEN_LINKED_FOLDER must reset active tab to InventoryTab.ALL via host.subViews",
            openLinkedBlock.contains("host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, \"all\")"),
        )
        val sheetFolderLinkBlock = infoSrc.substringAfter("InventoryActionLogic.ASSET_LINK_FOLDER -> {")
            .substringBefore("InventoryActionLogic.ASSET_ANIMATION -> {")
        assertTrue(
            "InventoryActionBottomSheet must resolve linked folder for ASSET_LINK_FOLDER",
            sheetFolderLinkBlock.contains("inv.resolveLinkedFolderId(item)"),
        )
        assertTrue(
            "InventoryActionBottomSheet must gate folder link actions on caps.canUseItemActions",
            sheetFolderLinkBlock.contains("caps.canUseItemActions"),
        )
        assertTrue(
            "InventoryActionBottomSheet must guard trashed linked folders",
            sheetFolderLinkBlock.contains("canCreateSubfolder"),
        )
        assertTrue(
            "InventoryActionBottomSheet must invoke onWearFolderOutfit for Wear",
            sheetFolderLinkBlock.contains("onWearFolderOutfit(linkedFolder, true)"),
        )
        assertTrue(
            "InventoryActionBottomSheet must invoke onWearFolderOutfit for Add",
            sheetFolderLinkBlock.contains("onWearFolderOutfit(linkedFolder, false)"),
        )
    }

    @Test
    fun inventoryScreenUsesSharedDestinationFolderPickerDialogWithConsistentTestTags() {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
        )
        val infoSrc = candidates.firstOrNull { it.exists() }?.readText()
            ?: error("Could not locate InfoScreens.kt")
        assertTrue(
            "Must define shared InventoryDestinationFolderPickerDialog helper",
            infoSrc.contains("private fun InventoryDestinationFolderPickerDialog("),
        )
        assertTrue(
            "Must call shared InventoryDestinationFolderPickerDialog",
            infoSrc.contains("InventoryDestinationFolderPickerDialog("),
        )
        assertTrue("Must expose move folder filter testTag", infoSrc.contains("inventory_move_folder_filter"))
        assertTrue("Must expose copy folder filter testTag", infoSrc.contains("inventory_copy_folder_filter"))
        assertTrue("Must expose link folder filter testTag", infoSrc.contains("inventory_link_folder_filter"))
        assertTrue("Must expose bulk move folder filter testTag", infoSrc.contains("inventory_bulk_move_filter"))
        assertTrue("Must expose bulk move dialog testTag", infoSrc.contains("inventory_bulk_move_dialog"))
    }

    @Test
    fun currentOutfitExcludedFromMoveTargetsAndBlocksRawMutations() {
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val cofSubfolderId = UUID.fromString("00000000-0000-4000-8000-000000000146")
        val wornShirtId = UUID.fromString("10000000-0000-4000-8000-000000000091")
        val cofLinkId = UUID.fromString("10000000-0000-4000-8000-000000000092")
        val cofDirectItemId = UUID.fromString("10000000-0000-4000-8000-000000000093")

        val wornShirt = InventoryItem(
            id = wornShirtId,
            parentId = customFolderId,
            name = "Worn Jacket",
            assetType = 5,
            invType = 18,
            description = "",
            assetId = UUID.fromString("20000000-0000-4000-8000-000000000091"),
            flags = WearableType.JACKET.code,
            ownerMask = InventoryPermissions.PERM_ALL,
        )
        val cofLink = InventoryItem(
            id = cofLinkId,
            parentId = cofId,
            name = "Worn Jacket",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = wornShirtId,
            flags = WearableType.JACKET.code,
            ownerMask = InventoryPermissions.PERM_ALL,
        )
        val cofDirectItem = wornShirt.copy(
            id = cofDirectItemId,
            parentId = cofSubfolderId,
            name = "Nested COF Item",
        )

        val base = sampleState()
        val cofFolder = InventoryFolder(cofId, rootId, "Current Outfit", 46, 1)
        val cofSubfolder = InventoryFolder(cofSubfolderId, cofId, "Nested COF", -1, 1)
        val state = base.copy(
            folders = base.folders + mapOf(
                cofId to cofFolder,
                cofSubfolderId to cofSubfolder,
            ),
            items = base.items + mapOf(
                customFolderId to listOf(wornShirt),
                cofId to listOf(cofLink),
                cofSubfolderId to listOf(cofDirectItem),
            ),
            loaded = base.loaded + setOf(customFolderId, cofId, cofSubfolderId),
        )

        assertTrue(state.isCurrentOutfitFolder(cofId))
        assertTrue(state.isCurrentOutfitFolder(cofSubfolderId))
        assertFalse(state.isCurrentOutfitFolder(customFolderId))
        assertTrue(state.isItemInCurrentOutfit(cofLink))
        assertTrue(state.isItemInCurrentOutfit(cofDirectItem))
        assertFalse(state.isItemInCurrentOutfit(wornShirt))

        val moveTargets = state.eligibleMoveTargets(movingFolderId = null).map { it.id }
        assertFalse("eligibleMoveTargets must exclude Current Outfit", cofId in moveTargets)
        assertFalse("eligibleMoveTargets must exclude Current Outfit descendants", cofSubfolderId in moveTargets)

        val bulkTargets = InventoryActionLogic.eligibleBulkMoveTargets(
            state = state,
            targets = listOf(InventoryTarget.Item(notecardItem)),
        ).map { it.id }
        assertFalse("eligibleBulkMoveTargets must exclude Current Outfit", cofId in bulkTargets)
        assertFalse("eligibleBulkMoveTargets must exclude Current Outfit descendants", cofSubfolderId in bulkTargets)

        for (folder in listOf(cofFolder, cofSubfolder)) {
            val folderCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(folder))
            assertFalse("COF folder ${folder.name} must block subfolder creation", folderCaps.canCreateSubfolder)
            assertFalse("COF folder ${folder.name} must block rename", folderCaps.canRename)
            assertFalse("COF folder ${folder.name} must block move", folderCaps.canMove)
            assertFalse("COF folder ${folder.name} must block move to Trash", folderCaps.canMoveToTrash)
            assertFalse("COF folder ${folder.name} must block permanent delete", folderCaps.canDeletePermanentlyWithConfirm)
            assertFalse("COF folder ${folder.name} must block share", folderCaps.canShare)
            assertTrue("COF folder ${folder.name} must be protected for bulk delete", InventoryActionLogic.isProtectedForBulkDelete(state, folder))
        }

        for (cofItem in listOf(cofLink, cofDirectItem)) {
            val itemCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(cofItem))
            assertFalse("COF item must block subfolder creation", itemCaps.canCreateSubfolder)
            assertFalse("COF item must block rename", itemCaps.canRename)
            assertFalse("COF item must block move", itemCaps.canMove)
            assertFalse("COF item must block copy", itemCaps.canCopy)
            assertFalse("COF item must block link creation", itemCaps.canCreateLink)
            assertFalse("COF item must block move to Trash", itemCaps.canMoveToTrash)
            assertFalse("COF item must block permanent delete", itemCaps.canDeletePermanentlyWithConfirm)
            assertFalse("COF item must block share", itemCaps.canShare)
            assertTrue("COF item must still allow Properties", itemCaps.canViewProperties)
            assertTrue("COF item must keep active wearable/detach actions available", itemCaps.canUseItemActions)
        }

        val wornMap = mapOf(
            WearableType.JACKET to listOf(
                WornWearable(
                    wearableType = WearableType.JACKET,
                    itemId = wornShirtId,
                    assetId = wornShirt.assetId!!,
                    name = wornShirt.name,
                ),
            ),
        )
        val bulkCofCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = state,
            targets = listOf(InventoryTarget.Item(cofLink)),
            wornWearables = wornMap,
        )
        assertFalse("Bulk move must be disabled for COF links", bulkCofCaps.canMove)
        assertFalse("Bulk move to Trash must be disabled for COF links", bulkCofCaps.canMoveToTrash)
        assertFalse("Bulk permanent delete must be disabled for COF links", bulkCofCaps.canDeletePermanently)
        assertFalse("Bulk share must be disabled for COF links", bulkCofCaps.canShare)
        assertTrue("Bulk detach/take-off must remain enabled for worn COF links", bulkCofCaps.canDetach)
    }

    @Test
    fun capabilitiesForBlocksItemActionsForLinksTargetingTrash() {
        val trashedShirtId = UUID.fromString("10000000-0000-4000-8000-000000000095")
        val linkToTrashedId = UUID.fromString("10000000-0000-4000-8000-000000000096")
        val trashedShirt = InventoryItem(
            id = trashedShirtId,
            parentId = trashId,
            name = "Trashed Shirt",
            assetType = 5,
            invType = 18,
            description = "",
            assetId = UUID.fromString("20000000-0000-4000-8000-000000000095"),
            flags = WearableType.SHIRT.code,
        )
        val linkToTrashed = InventoryItem(
            id = linkToTrashedId,
            parentId = customFolderId,
            name = "Link to Trashed Shirt",
            assetType = 24,
            invType = 18,
            description = "",
            assetId = trashedShirtId,
            flags = WearableType.SHIRT.code,
        )
        val base = sampleState()
        val state = base.copy(
            items = base.items + mapOf(
                trashId to listOf(trashedShirt),
                customFolderId to listOf(linkToTrashed),
            ),
        )

        val trashedCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(trashedShirt))
        assertFalse("Trashed item must hide active item actions", trashedCaps.canUseItemActions)
        assertTrue("Trashed item must keep Restore from Trash", trashedCaps.canRestoreFromTrash)
        assertTrue("Trashed item must keep Delete Permanently", trashedCaps.canDeletePermanentlyWithConfirm)
        assertTrue("Trashed item must keep Properties", trashedCaps.canViewProperties)

        val linkCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(linkToTrashed))
        assertFalse("Link resolving into Trash must hide active item actions", linkCaps.canUseItemActions)
    }

    @Test
    fun inventoryScreenGatesToolbarAndOutfitBannerOnCurrentOutfitSubtree() {
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val cofSubfolderId = UUID.fromString("00000000-0000-4000-8000-000000000146")
        val base = sampleState()
        val state = base.copy(
            folders = base.folders + mapOf(
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                cofSubfolderId to InventoryFolder(cofSubfolderId, cofId, "Subfolder", -1, 1),
            ),
            loaded = base.loaded + setOf(cofId, cofSubfolderId),
        )
        val cofVisible = InventoryActionLogic.resolveVisibleEntries(state, cofId, "", InventoryFilterState(tab = InventoryTab.ALL))
        val cofContext = InventoryActionLogic.resolveTabFolderContext(state, InventoryTab.ALL, cofId, cofVisible)
        assertTrue("Current Outfit root must set isInCurrentOutfitSubtree", cofContext.isInCurrentOutfitSubtree)
        assertFalse("Current Outfit root must disable canCreateInFolder", cofContext.canCreateInFolder)
        assertFalse("Current Outfit root must disable canWearFolderOutfit", cofContext.canWearFolderOutfit)

        val cofSubVisible = InventoryActionLogic.resolveVisibleEntries(state, cofSubfolderId, "", InventoryFilterState(tab = InventoryTab.ALL))
        val cofSubContext = InventoryActionLogic.resolveTabFolderContext(state, InventoryTab.ALL, cofSubfolderId, cofSubVisible)
        assertTrue("Current Outfit subfolder must set isInCurrentOutfitSubtree", cofSubContext.isInCurrentOutfitSubtree)
        assertFalse("Current Outfit subfolder must disable canCreateInFolder", cofSubContext.canCreateInFolder)
        assertFalse("Current Outfit subfolder must disable canWearFolderOutfit", cofSubContext.canWearFolderOutfit)

        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
        )
        val infoSrc = candidates.firstOrNull { it.exists() }?.readText()
            ?: error("Could not locate InfoScreens.kt")
        assertTrue(
            "InventoryScreen must resolve tabContext via InventoryActionLogic.resolveTabFolderContext",
            infoSrc.contains("InventoryActionLogic.resolveTabFolderContext("),
        )
        assertTrue(
            "InventoryScreen toolbar creation buttons must be gated on tabContext.canCreateInFolder",
            infoSrc.contains("else if (tabContext.canCreateInFolder)"),
        )
        assertTrue(
            "InventoryScreen folder outfit banner must be gated on tabContext.canWearFolderOutfit",
            infoSrc.contains("if (wearableCountInFolder > 0 && tabContext.canWearFolderOutfit && outfitFolderId != null)"),
        )
    }

    @Test
    fun capabilitiesForAndBulkCapabilitiesForFlagUnloadedShareSubtreesAndRecomputeAfterLoad() {
        val base = sampleState()
        val customFolder = base.folders[customFolderId]!!

        // In sampleState(), customFolderId is not in loaded while nestedCustomId is loaded.
        val unloadedCaps = InventoryActionLogic.capabilitiesFor(base, InventoryTarget.Folder(customFolder))
        assertTrue("Unloaded folder remains shareable so picker can trigger prefetch", unloadedCaps.canShare)
        assertTrue("Unloaded folder in subtree must flag hasUnloadedShareSubtree", unloadedCaps.hasUnloadedShareSubtree)

        val unloadedBulkCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = base,
            targets = listOf(InventoryTarget.Folder(customFolder)),
        )
        assertTrue(unloadedBulkCaps.canShare)
        assertTrue(unloadedBulkCaps.hasUnloadedShareSubtree)

        // Once every folder in the subtree is loaded with a no-copy transferable item,
        // hasUnloadedShareSubtree clears and requiresNoCopyTransferConfirm becomes true.
        val noCopyNested = InventoryItem(
            id = UUID.fromString("61000000-0000-4000-8000-000000000010"),
            parentId = nestedCustomId,
            name = "Rare Ticket",
            assetType = InventoryActionLogic.ASSET_NOTECARD,
            invType = 7,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryPermissions.PERM_TRANSFER,
        )
        val fullyLoadedNoCopyState = base.copy(
            items = base.items + (nestedCustomId to listOf(noCopyNested)),
            loaded = base.loaded + customFolderId + nestedCustomId,
        )
        val loadedNoCopyCaps = InventoryActionLogic.capabilitiesFor(
            fullyLoadedNoCopyState,
            InventoryTarget.Folder(customFolder),
        )
        assertTrue(loadedNoCopyCaps.canShare)
        assertFalse(loadedNoCopyCaps.hasUnloadedShareSubtree)
        assertTrue(loadedNoCopyCaps.requiresNoCopyTransferConfirm)
        assertNull(InventoryActionLogic.shareValidationError(fullyLoadedNoCopyState, InventoryTarget.Folder(customFolder)))

        val loadedBulkNoCopyCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = fullyLoadedNoCopyState,
            targets = listOf(InventoryTarget.Folder(customFolder)),
        )
        assertTrue(loadedBulkNoCopyCaps.canShare)
        assertFalse(loadedBulkNoCopyCaps.hasUnloadedShareSubtree)
        assertTrue(loadedBulkNoCopyCaps.requiresNoCopyTransferConfirm)
        assertNull(
            InventoryActionLogic.bulkShareValidationError(
                fullyLoadedNoCopyState,
                listOf(InventoryTarget.Folder(customFolder)),
            ),
        )

        // When a newly loaded subfolder contains a link or no-transfer item, canShare flips to false
        // and shareValidationError explains why.
        val linkNested = noCopyNested.copy(
            id = UUID.fromString("61000000-0000-4000-8000-000000000011"),
            assetType = InventoryActionLogic.ASSET_LINK,
        )
        val loadedLinkState = fullyLoadedNoCopyState.copy(
            items = fullyLoadedNoCopyState.items + (nestedCustomId to listOf(linkNested)),
        )
        val linkCaps = InventoryActionLogic.capabilitiesFor(loadedLinkState, InventoryTarget.Folder(customFolder))
        assertFalse(linkCaps.canShare)
        assertFalse(linkCaps.hasUnloadedShareSubtree)
        assertEquals(
            "Folders containing inventory links cannot be shared directly.",
            InventoryActionLogic.shareValidationError(loadedLinkState, InventoryTarget.Folder(customFolder)),
        )

        val noTransferNested = noCopyNested.copy(
            id = UUID.fromString("61000000-0000-4000-8000-000000000012"),
            ownerMask = InventoryPermissions.PERM_COPY,
        )
        val loadedNoTransferState = fullyLoadedNoCopyState.copy(
            items = fullyLoadedNoCopyState.items + (nestedCustomId to listOf(noTransferNested)),
        )
        val noTransferBulkCaps = InventoryActionLogic.bulkCapabilitiesFor(
            state = loadedNoTransferState,
            targets = listOf(InventoryTarget.Folder(customFolder)),
        )
        assertFalse(noTransferBulkCaps.canShare)
        assertFalse(noTransferBulkCaps.hasUnloadedShareSubtree)
        assertEquals(
            "Folders containing non-transferable items cannot be shared.",
            InventoryActionLogic.bulkShareValidationError(
                loadedNoTransferState,
                listOf(InventoryTarget.Folder(customFolder)),
            ),
        )
    }

    @Test
    fun shareDialogFlowsPrefetchUnloadedSubtreesGateConfirmationAndUseAsyncFolderShare() {
        val infoCandidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
        )
        val dialogsCandidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/InventoryDialogs.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/InventoryDialogs.kt"),
        )
        val infoSrc = infoCandidates.firstOrNull { it.exists() }?.readText()
            ?: error("Could not locate InfoScreens.kt")
        val dialogsSrc = dialogsCandidates.firstOrNull { it.exists() }?.readText()
            ?: error("Could not locate InventoryDialogs.kt")

        assertTrue(
            "Single-target share flow must prefetch unloaded subfolders via fetchInventorySubtreeAsync",
            infoSrc.contains("host.session.fetchInventorySubtreeAsync(target.folder.id)"),
        )
        assertTrue(
            "Single-target folder share must invoke shareInventoryFolderAsync",
            infoSrc.contains("host.session.shareInventoryFolderAsync("),
        )
        assertTrue(
            "Bulk share flow must prefetch unloaded subfolders via fetchInventorySubtreesAsync",
            infoSrc.contains("host.session.fetchInventorySubtreesAsync(selectedFolderIds)"),
        )
        assertTrue(
            "ResidentPickerDialog must gate recipient selection while verifying or blocked",
            dialogsSrc.contains("val canConfirmRecipient = !isVerifyingShare && shareBlockedMessage == null") &&
                dialogsSrc.contains("if (!canConfirmRecipient) return"),
        )
    }

    @Test
    fun resolveTabFolderContextHandlesAllTabTrashSubtreeAndGlobalSearch() {
        val base = sampleState()
        val normalVisible = InventoryActionLogic.resolveVisibleEntries(base, customFolderId, "", InventoryFilterState(tab = InventoryTab.ALL))
        val normalCtx = InventoryActionLogic.resolveTabFolderContext(base, InventoryTab.ALL, customFolderId, normalVisible)
        assertEquals(customFolderId, normalCtx.actionFolderId)
        assertEquals("Builds", normalCtx.actionFolder?.name)
        assertFalse(normalCtx.isTrashRoot)
        assertFalse(normalCtx.isInTrashSubtree)
        assertFalse(normalCtx.isInCurrentOutfitSubtree)
        assertFalse(normalCtx.canEmptyTrash)
        assertTrue(normalCtx.canCreateInFolder)
        assertTrue(normalCtx.canWearFolderOutfit)
        assertEquals(customFolderId, normalCtx.manualRefreshFolderId)
        // customFolderId is unloaded in sampleState()
        assertEquals(customFolderId, normalCtx.unloadedRefreshFolderId)

        val trashVisible = InventoryActionLogic.resolveVisibleEntries(base, trashId, "", InventoryFilterState(tab = InventoryTab.ALL))
        val trashCtx = InventoryActionLogic.resolveTabFolderContext(base, InventoryTab.ALL, trashId, trashVisible)
        assertEquals(trashId, trashCtx.actionFolderId)
        assertTrue(trashCtx.isTrashRoot)
        assertTrue(trashCtx.isInTrashSubtree)
        assertTrue(trashCtx.canEmptyTrash)
        assertFalse(trashCtx.canCreateInFolder)
        assertFalse(trashCtx.canWearFolderOutfit)

        val trashedSubVisible = InventoryActionLogic.resolveVisibleEntries(base, trashedSubfolderId, "", InventoryFilterState(tab = InventoryTab.ALL))
        val trashedSubCtx = InventoryActionLogic.resolveTabFolderContext(base, InventoryTab.ALL, trashedSubfolderId, trashedSubVisible)
        assertFalse(trashedSubCtx.isTrashRoot)
        assertTrue(trashedSubCtx.isInTrashSubtree)
        assertFalse(trashedSubCtx.canEmptyTrash)
        assertFalse(trashedSubCtx.canCreateInFolder)
        assertFalse(trashedSubCtx.canWearFolderOutfit)
        // trashedSubfolderId is loaded; unloadedRefreshFolderId selects the first unloaded folder in state.folders.keys
        assertEquals(texturesId, trashedSubCtx.unloadedRefreshFolderId)

        val searchVisible = InventoryActionLogic.resolveVisibleEntries(base, trashId, "skybox", InventoryFilterState(tab = InventoryTab.ALL))
        val searchCtx = InventoryActionLogic.resolveTabFolderContext(base, InventoryTab.ALL, trashId, searchVisible)
        assertTrue(searchVisible.isGlobalSearch)
        assertFalse(searchCtx.canEmptyTrash)
        assertFalse(searchCtx.canCreateInFolder)
        assertFalse(searchCtx.canWearFolderOutfit)
    }

    @Test
    fun resolveTabFolderContextTargetsReceivedItemsOnInboxEvenWhenAllTabIsOnTrash() {
        val inboxId = UUID.fromString("00000000-0000-4000-8000-000000000050")
        val base = sampleState()
        val stateWithInbox = base.copy(
            folders = base.folders + (inboxId to InventoryFolder(inboxId, rootId, "Received Items", 50, 1)),
        )
        val inboxVisible = InventoryActionLogic.resolveVisibleEntries(
            state = stateWithInbox,
            currentFolderId = trashId,
            query = "",
            filter = InventoryFilterState(tab = InventoryTab.INBOX),
        )
        val ctx = InventoryActionLogic.resolveTabFolderContext(stateWithInbox, InventoryTab.INBOX, trashId, inboxVisible)
        assertEquals(inboxId, ctx.actionFolderId)
        assertEquals("Received Items", ctx.actionFolder?.name)
        assertFalse("INBOX must not inherit Trash root guard from ALL tab", ctx.isTrashRoot)
        assertFalse("INBOX must not inherit Trash subtree guard from ALL tab", ctx.isInTrashSubtree)
        assertFalse("INBOX must hide Empty Trash", ctx.canEmptyTrash)
        assertTrue("INBOX must allow creating items/folders in Received Items", ctx.canCreateInFolder)
        assertTrue("INBOX must allow wearing outfit from Received Items", ctx.canWearFolderOutfit)
        assertEquals(inboxId, ctx.manualRefreshFolderId)
        assertEquals("Unloaded Received Items must be prioritized for unloadedRefreshFolderId", inboxId, ctx.unloadedRefreshFolderId)

        // When Received Items is already loaded, unloadedRefreshFolderId advances to first unloaded folder.
        val loadedInboxState = stateWithInbox.copy(loaded = stateWithInbox.loaded + inboxId)
        val loadedCtx = InventoryActionLogic.resolveTabFolderContext(loadedInboxState, InventoryTab.INBOX, trashId, inboxVisible)
        assertEquals(inboxId, loadedCtx.manualRefreshFolderId)
        assertEquals(texturesId, loadedCtx.unloadedRefreshFolderId)

        // When Received Items is missing, INBOX hides creation/outfit actions and never refreshes ALL tab folder.
        val missingInboxVisible = InventoryActionLogic.resolveVisibleEntries(
            state = base,
            currentFolderId = trashId,
            query = "",
            filter = InventoryFilterState(tab = InventoryTab.INBOX),
        )
        val missingCtx = InventoryActionLogic.resolveTabFolderContext(base, InventoryTab.INBOX, trashId, missingInboxVisible)
        assertNull(missingCtx.actionFolderId)
        assertNull(missingCtx.actionFolder)
        assertFalse(missingCtx.canEmptyTrash)
        assertFalse(missingCtx.canCreateInFolder)
        assertFalse(missingCtx.canWearFolderOutfit)
        assertNull("Missing Received Items must not silently refresh ALL tab folder", missingCtx.manualRefreshFolderId)
        assertEquals(texturesId, missingCtx.unloadedRefreshFolderId)
    }

    @Test
    fun resolveTabFolderContextTargetsCurrentOutfitOnWornAndUnloadedOrRootOnRecent() {
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val base = sampleState()
        val stateWithCof = base.copy(
            folders = base.folders + (cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1)),
        )

        val wornVisible = InventoryActionLogic.resolveVisibleEntries(
            state = stateWithCof,
            currentFolderId = customFolderId,
            query = "",
            filter = InventoryFilterState(tab = InventoryTab.WORN),
        )
        val wornCtx = InventoryActionLogic.resolveTabFolderContext(stateWithCof, InventoryTab.WORN, customFolderId, wornVisible)
        assertEquals(cofId, wornCtx.actionFolderId)
        assertTrue(wornCtx.isInCurrentOutfitSubtree)
        assertFalse(wornCtx.canEmptyTrash)
        assertFalse(wornCtx.canCreateInFolder)
        assertFalse(wornCtx.canWearFolderOutfit)
        assertEquals(cofId, wornCtx.manualRefreshFolderId)
        assertEquals(cofId, wornCtx.unloadedRefreshFolderId)

        // Missing Current Outfit on WORN does not silently refresh ALL tab folder.
        val missingWornVisible = InventoryActionLogic.resolveVisibleEntries(
            state = base,
            currentFolderId = customFolderId,
            query = "",
            filter = InventoryFilterState(tab = InventoryTab.WORN),
        )
        val missingWornCtx = InventoryActionLogic.resolveTabFolderContext(base, InventoryTab.WORN, customFolderId, missingWornVisible)
        assertNull(missingWornCtx.actionFolderId)
        assertFalse(missingWornCtx.canCreateInFolder)
        assertFalse(missingWornCtx.canWearFolderOutfit)
        assertNull(missingWornCtx.manualRefreshFolderId)
        assertEquals(texturesId, missingWornCtx.unloadedRefreshFolderId)

        // RECENT selects the first unloaded folder, or falls back to rootId when all folders are loaded.
        val recentVisible = InventoryActionLogic.resolveVisibleEntries(
            state = base,
            currentFolderId = customFolderId,
            query = "",
            filter = InventoryFilterState(tab = InventoryTab.RECENT),
        )
        val recentUnloadedCtx = InventoryActionLogic.resolveTabFolderContext(base, InventoryTab.RECENT, customFolderId, recentVisible)
        assertNull(recentUnloadedCtx.actionFolderId)
        assertFalse(recentUnloadedCtx.canEmptyTrash)
        assertFalse(recentUnloadedCtx.canCreateInFolder)
        assertFalse(recentUnloadedCtx.canWearFolderOutfit)
        assertEquals(texturesId, recentUnloadedCtx.manualRefreshFolderId)
        assertEquals(texturesId, recentUnloadedCtx.unloadedRefreshFolderId)

        val allLoadedState = base.copy(loaded = base.folders.keys)
        val recentAllLoadedCtx = InventoryActionLogic.resolveTabFolderContext(allLoadedState, InventoryTab.RECENT, customFolderId, recentVisible)
        assertEquals(rootId, recentAllLoadedCtx.manualRefreshFolderId)
        assertEquals(rootId, recentAllLoadedCtx.unloadedRefreshFolderId)
    }

    @Test
    fun libraryTabCountsUnloadedLibraryFoldersAndResolvesRefreshTarget() {
        val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
        val libClothingId = UUID.fromString("00000000-0000-4000-8000-000000000101")
        val libObjectsId = UUID.fromString("00000000-0000-4000-8000-000000000102")
        val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")
        val libItem = InventoryItem(
            id = UUID.fromString("20000000-0000-4000-8000-000000000101"),
            parentId = libClothingId,
            name = "Starter Jacket",
            assetType = 5,
            invType = 5,
            description = "",
            assetId = null,
            ownerId = libOwnerId,
        )

        val base = sampleState()
        val withUnloadedLib = base.copy(
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
            folders = base.folders + mapOf(
                libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
                libClothingId to InventoryFolder(libClothingId, libRootId, "Clothing", 5, 1),
                libObjectsId to InventoryFolder(libObjectsId, libRootId, "Objects", 6, 1),
            ),
            items = base.items + (libClothingId to listOf(libItem)),
            loaded = base.loaded + libRootId,
        )
        val libFilter = InventoryFilterState(tab = InventoryTab.LIBRARY)

        // Two Library subfolders are unloaded; personal unloaded folders in sampleState() are excluded.
        assertEquals(2, InventoryActionLogic.unloadedLibraryFolderCount(withUnloadedLib))
        val browseVisible = InventoryActionLogic.resolveVisibleEntries(withUnloadedLib, libRootId, "", libFilter)
        assertEquals(2, browseVisible.unloadedFolderCount)
        val searchVisible = InventoryActionLogic.resolveVisibleEntries(withUnloadedLib, libRootId, "Starter", libFilter)
        assertTrue(searchVisible.isGlobalSearch)
        assertEquals(2, searchVisible.unloadedFolderCount)

        // Personal ALL tab continues to count only personal unloaded folders.
        val allVisible = InventoryActionLogic.resolveVisibleEntries(withUnloadedLib, rootId, "", InventoryFilterState(tab = InventoryTab.ALL))
        assertEquals(base.unloadedFolderCount, allVisible.unloadedFolderCount)

        // When active Library folder is loaded, unloadedRefreshFolderId targets the first unloaded Library subfolder.
        val loadedRootCtx = InventoryActionLogic.resolveTabFolderContext(withUnloadedLib, InventoryTab.LIBRARY, libRootId, searchVisible)
        assertEquals(libClothingId, loadedRootCtx.unloadedRefreshFolderId)

        // When active Library subfolder is itself unloaded, unloadedRefreshFolderId targets that active subfolder.
        val unloadedSubCtx = InventoryActionLogic.resolveTabFolderContext(withUnloadedLib, InventoryTab.LIBRARY, libObjectsId, searchVisible)
        assertEquals(libObjectsId, unloadedSubCtx.unloadedRefreshFolderId)

        // When Library root itself is unloaded and active, unloadedRefreshFolderId targets Library root and count includes it.
        val rootUnloadedState = withUnloadedLib.copy(loaded = base.loaded)
        assertEquals(3, InventoryActionLogic.unloadedLibraryFolderCount(rootUnloadedState))
        val unloadedRootCtx = InventoryActionLogic.resolveTabFolderContext(rootUnloadedState, InventoryTab.LIBRARY, libRootId, searchVisible)
        assertEquals(libRootId, unloadedRootCtx.unloadedRefreshFolderId)

        // Once all Library folders are loaded, count drops to 0 and refresh falls back to active Library folder or libraryRootId.
        val allLibLoaded = withUnloadedLib.copy(loaded = withUnloadedLib.loaded + setOf(libClothingId, libObjectsId))
        assertEquals(0, InventoryActionLogic.unloadedLibraryFolderCount(allLibLoaded))
        assertEquals(0, InventoryActionLogic.resolveVisibleEntries(allLibLoaded, libRootId, "Starter", libFilter).unloadedFolderCount)
        val allLoadedSubCtx = InventoryActionLogic.resolveTabFolderContext(allLibLoaded, InventoryTab.LIBRARY, libClothingId, searchVisible)
        assertEquals(libClothingId, allLoadedSubCtx.unloadedRefreshFolderId)
        val allLoadedFallbackCtx = InventoryActionLogic.resolveTabFolderContext(allLibLoaded, InventoryTab.LIBRARY, rootId, searchVisible)
        assertEquals(libRootId, allLoadedFallbackCtx.unloadedRefreshFolderId)

        // When libraryRootId is null (e.g. OpenSim grid without Library), count is 0 and refresh target is null.
        assertEquals(0, InventoryActionLogic.unloadedLibraryFolderCount(base))
        val noLibVisible = InventoryActionLogic.resolveVisibleEntries(base, rootId, "Starter", libFilter)
        assertEquals(0, noLibVisible.unloadedFolderCount)
        val noLibCtx = InventoryActionLogic.resolveTabFolderContext(base, InventoryTab.LIBRARY, rootId, noLibVisible)
        assertNull(noLibCtx.unloadedRefreshFolderId)
    }

    @Test
    fun inventorySearchMatchesUuidsCreatorNamesLinksAndSkipsZeroUuidsAcrossAllFiveTabs() = runBlocking {
        val cofId = UUID.fromString("11111111-1111-4111-8111-111111111146")
        val inboxId = UUID.fromString("11111111-1111-4111-8111-111111111138")
        val libRootId = UUID.fromString("11111111-1111-4111-8111-111111111190")
        val libObjectsId = UUID.fromString("11111111-1111-4111-8111-111111111191")
        val libOwnerId = UUID.fromString("11111111-1111-4111-8111-111111111199")
        val creatorId = UUID.fromString("abcdef12-3456-4789-8abc-def123456789")
        val knownNames = mapOf(creatorId to "Morgan Creator")

        val wornItem = InventoryItem(
            id = UUID.fromString("22222222-1111-4222-8333-444444444441"),
            parentId = customFolderId,
            name = "Cyber Visor",
            assetType = 6,
            invType = 6,
            description = "HUD visor",
            assetId = UUID.fromString("33333333-1111-4222-8333-444444444441"),
            creatorId = creatorId,
            creationDate = 1_765_001_000,
        )
        val wornLink = InventoryItem(
            id = UUID.fromString("22222222-1111-4222-8333-444444444442"),
            parentId = cofId,
            name = "Current Visor Link",
            assetType = 24,
            invType = 6,
            description = "",
            assetId = wornItem.id,
            creatorId = UUID(0L, 0L),
            creationDate = 1_765_001_100,
        )
        val inboxItem = InventoryItem(
            id = UUID.fromString("22222222-1111-4222-8333-444444444443"),
            parentId = inboxId,
            name = "Marketplace Delivery",
            assetType = 6,
            invType = 6,
            description = "Boxed delivery",
            assetId = UUID.fromString("33333333-1111-4222-8333-444444444443"),
            creatorId = creatorId,
            creationDate = 1_765_001_200,
        )
        val libraryItem = InventoryItem(
            id = UUID.fromString("22222222-1111-4222-8333-444444444444"),
            parentId = libObjectsId,
            name = "Starter Lamp",
            assetType = 6,
            invType = 6,
            description = "Library prop",
            assetId = UUID.fromString("33333333-1111-4222-8333-444444444444"),
            creatorId = creatorId,
            ownerId = libOwnerId,
            creationDate = 1_765_001_300,
        )
        val zeroUuidItem = InventoryItem(
            id = UUID.fromString("22222222-1111-4222-8333-444444444445"),
            parentId = customFolderId,
            name = "Blank Prim",
            assetType = 6,
            invType = 6,
            description = "Unassigned ids",
            assetId = UUID(0L, 0L),
            creatorId = UUID(0L, 0L),
            creationDate = 1_765_001_400,
        )

        val state = InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
            folders = listOf(
                InventoryFolder(rootId, null, "My Inventory", 8, 1),
                InventoryFolder(customFolderId, rootId, "Builds", -1, 1),
                InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                InventoryFolder(inboxId, rootId, "Received Items", 50, 1),
                InventoryFolder(libRootId, null, "Library", 8, 1),
                InventoryFolder(libObjectsId, libRootId, "Objects", 6, 1),
            ).associateBy { it.id },
            items = mapOf(
                customFolderId to listOf(wornItem, zeroUuidItem),
                cofId to listOf(wornLink),
                inboxId to listOf(inboxItem),
                libObjectsId to listOf(libraryItem),
            ),
            loaded = setOf(rootId, customFolderId, cofId, inboxId, libRootId, libObjectsId),
        )

        // matchesFilters supports item UUID, asset UUID, creator UUID, cached creator name, AT_LINK target, and skips zero UUIDs
        val defaultFilter = InventoryFilterState(tab = InventoryTab.ALL)
        assertTrue(InventoryActionLogic.matchesFilters(state, wornItem, wornItem.id.toString(), defaultFilter))
        assertTrue(InventoryActionLogic.matchesFilters(state, wornItem, "444444444441", defaultFilter))
        assertTrue(InventoryActionLogic.matchesFilters(state, wornItem, wornItem.assetId.toString(), defaultFilter))
        assertTrue(InventoryActionLogic.matchesFilters(state, wornItem, creatorId.toString(), defaultFilter))
        assertTrue(InventoryActionLogic.matchesFilters(state, wornItem, "morgan", defaultFilter, knownNames))
        assertTrue(InventoryActionLogic.matchesFilters(state, wornLink, wornItem.id.toString(), defaultFilter))
        assertTrue(InventoryActionLogic.matchesFilters(state, wornLink, wornItem.assetId.toString(), defaultFilter))
        assertTrue(InventoryActionLogic.matchesFilters(state, wornLink, "Morgan Creator", defaultFilter, knownNames))
        assertFalse(InventoryActionLogic.matchesFilters(state, zeroUuidItem, "0000", defaultFilter, knownNames))

        // ALL tab: matches target item and AT_LINK by target UUID, asset UUID, creator UUID, and cached creator name
        val allByTargetUuid = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = wornItem.id.toString(),
            filter = InventoryFilterState(tab = InventoryTab.ALL),
            knownNames = knownNames,
        )
        assertEquals(setOf(wornItem.id, wornLink.id), allByTargetUuid.items.map { it.id }.toSet())

        val allByCreatorName = InventoryActionLogic.resolveVisibleEntriesOffMainThread(
            state = state,
            currentFolderId = rootId,
            query = "morgan",
            filter = InventoryFilterState(tab = InventoryTab.ALL),
            knownNames = knownNames,
        )
        assertEquals(setOf(wornItem.id, wornLink.id, inboxItem.id), allByCreatorName.items.map { it.id }.toSet())

        // RECENT tab: matches by partial asset UUID and cached creator name (non-link items)
        val recentByAsset = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "33333333-1111-4222-8333-444444444443",
            filter = InventoryFilterState(tab = InventoryTab.RECENT),
            knownNames = knownNames,
        )
        assertEquals(listOf(inboxItem.id), recentByAsset.items.map { it.id })

        val recentByCreator = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "Morgan Creator",
            filter = InventoryFilterState(tab = InventoryTab.RECENT),
            knownNames = knownNames,
        )
        assertEquals(setOf(wornItem.id, inboxItem.id), recentByCreator.items.map { it.id }.toSet())

        // WORN tab: matches by item UUID, creator UUID, and cached creator name
        val wornByCreator = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "morgan",
            filter = InventoryFilterState(tab = InventoryTab.WORN),
            wornAttachmentIds = setOf(wornItem.id),
            knownNames = knownNames,
        )
        assertEquals(listOf(wornItem.id), wornByCreator.items.map { it.id })

        val wornByAsset = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = wornItem.assetId.toString(),
            filter = InventoryFilterState(tab = InventoryTab.WORN),
            wornAttachmentIds = setOf(wornItem.id),
        )
        assertEquals(listOf(wornItem.id), wornByAsset.items.map { it.id })

        // INBOX tab: matches by item UUID and cached creator name
        val inboxByUuid = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = inboxItem.id.toString(),
            filter = InventoryFilterState(tab = InventoryTab.INBOX),
            knownNames = knownNames,
        )
        assertEquals(listOf(inboxItem.id), inboxByUuid.items.map { it.id })

        val inboxByCreator = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = rootId,
            query = "Morgan",
            filter = InventoryFilterState(tab = InventoryTab.INBOX),
            knownNames = knownNames,
        )
        assertEquals(listOf(inboxItem.id), inboxByCreator.items.map { it.id })

        // LIBRARY tab: matches by asset UUID, creator UUID, and cached creator name
        val libraryByAsset = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = libRootId,
            query = libraryItem.assetId.toString(),
            filter = InventoryFilterState(tab = InventoryTab.LIBRARY),
            knownNames = knownNames,
        )
        assertEquals(listOf(libraryItem.id), libraryByAsset.items.map { it.id })

        val libraryByCreator = InventoryActionLogic.resolveVisibleEntries(
            state = state,
            currentFolderId = libRootId,
            query = "Morgan",
            filter = InventoryFilterState(tab = InventoryTab.LIBRARY),
            knownNames = knownNames,
        )
        assertEquals(listOf(libraryItem.id), libraryByCreator.items.map { it.id })

        // Zero-UUID exclusion holds across all tabs
        for (tab in InventoryTab.entries) {
            val zeroResult = InventoryActionLogic.resolveVisibleEntries(
                state = state,
                currentFolderId = if (tab == InventoryTab.LIBRARY) libRootId else rootId,
                query = "0000",
                filter = InventoryFilterState(tab = tab),
                wornAttachmentIds = setOf(wornItem.id),
                knownNames = knownNames,
            )
            assertTrue("Query '0000' must not match zero-UUID items in tab $tab", zeroResult.items.isEmpty())
        }
    }

    @Test
    fun resolveSavedOutfitItemActionsCoversUnwornWornStackableBodyPartAndAttachmentLinks() {
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val clothingId = UUID.fromString("00000000-0000-4000-8000-000000000050")
        val bodyPartsId = UUID.fromString("00000000-0000-4000-8000-000000000051")
        val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000052")
        val outfitId = UUID.fromString("00000000-0000-4000-8000-000000000053")

        val jacketTarget = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = clothingId,
            name = "Leather Jacket",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            description = "",
            flags = WearableType.JACKET.code,
            assetId = UUID.fromString("40000000-0000-4000-8000-000000000001"),
        )
        val jacketLink = InventoryItem(
            id = UUID.fromString("31000000-0000-4000-8000-000000000001"),
            parentId = outfitId,
            name = "Leather Jacket (link)",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 18,
            description = "",
            flags = WearableType.JACKET.code,
            assetId = jacketTarget.id,
        )

        val shapeTarget = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            parentId = bodyPartsId,
            name = "Tall Shape",
            assetType = InventoryActionLogic.ASSET_BODY_PART,
            invType = 18,
            description = "",
            flags = WearableType.SHAPE.code,
            assetId = UUID.fromString("40000000-0000-4000-8000-000000000002"),
        )
        val shapeLink = InventoryItem(
            id = UUID.fromString("31000000-0000-4000-8000-000000000002"),
            parentId = outfitId,
            name = "Tall Shape",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 18,
            description = "",
            flags = WearableType.SHAPE.code,
            assetId = shapeTarget.id,
        )

        val physicsTarget = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000003"),
            parentId = clothingId,
            name = "Soft Physics",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            description = "",
            flags = WearableType.PHYSICS.code,
            assetId = UUID.fromString("40000000-0000-4000-8000-000000000003"),
        )
        val physicsLink = InventoryItem(
            id = UUID.fromString("31000000-0000-4000-8000-000000000003"),
            parentId = outfitId,
            name = "Soft Physics",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 18,
            description = "",
            flags = WearableType.PHYSICS.code,
            assetId = physicsTarget.id,
        )

        val glassesTarget = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000004"),
            parentId = objectsId,
            name = "Aviator Shades",
            assetType = InventoryActionLogic.ASSET_OBJECT,
            invType = 6,
            description = "",
            assetId = UUID.fromString("40000000-0000-4000-8000-000000000004"),
        )
        val glassesLink = InventoryItem(
            id = UUID.fromString("31000000-0000-4000-8000-000000000004"),
            parentId = outfitId,
            name = "Aviator Shades",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 6,
            description = "",
            assetId = glassesTarget.id,
        )

        val cofGlassesLink = InventoryItem(
            id = UUID.fromString("32000000-0000-4000-8000-000000000004"),
            parentId = cofId,
            name = "Aviator Shades",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 6,
            description = "",
            assetId = glassesTarget.id,
        )

        val notecardLink = InventoryItem(
            id = UUID.fromString("31000000-0000-4000-8000-000000000005"),
            parentId = outfitId,
            name = "Credits Note",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 7,
            description = "",
            assetId = notecardItem.id,
        )

        val folders = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
            InventoryFolder(bodyPartsId, rootId, "Body Parts", 13, 1),
            InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            InventoryFolder(outfitId, rootId, "Streetwear", -1, 1),
        ).associateBy { it.id }

        val state = InventoryState(
            rootId = rootId,
            folders = folders,
            items = mapOf(
                clothingId to listOf(jacketTarget, physicsTarget),
                bodyPartsId to listOf(shapeTarget),
                objectsId to listOf(glassesTarget),
                nestedCustomId to listOf(notecardItem),
                outfitId to listOf(jacketLink, shapeLink, physicsLink, glassesLink, notecardLink),
            ),
            loaded = setOf(rootId, cofId, clothingId, bodyPartsId, objectsId, outfitId),
        )

        // 1. Unworn stackable clothing link -> primary ADD, both Add and Wear (Replace) available.
        val unwornJacket = InventoryActionLogic.resolveSavedOutfitItemActions(
            state = state,
            item = jacketLink,
            wornWearables = emptyMap(),
            wornAttachmentIds = emptySet(),
        )
        assertEquals("Leather Jacket", unwornJacket.resolvedName)
        assertEquals("Jacket", unwornJacket.typeLabel)
        assertFalse(unwornJacket.isWorn)
        assertTrue(unwornJacket.isWearable)
        assertFalse(unwornJacket.isAttachment)
        assertTrue(unwornJacket.supportsLayering)
        assertEquals(SavedOutfitItemPrimaryAction.ADD, unwornJacket.primaryAction)
        assertTrue(unwornJacket.canAdd)
        assertTrue(unwornJacket.canWearReplace)
        assertFalse(unwornJacket.canTakeOffOrDetach)
        assertTrue(unwornJacket.canRemoveFromOutfit)

        // 2. Worn stackable clothing link -> primary TAKE_OFF, layering overflow options remain available.
        val wornJacket = InventoryActionLogic.resolveSavedOutfitItemActions(
            state = state,
            item = jacketLink,
            wornWearables = mapOf(
                WearableType.JACKET to listOf(
                    WornWearable(
                        wearableType = WearableType.JACKET,
                        itemId = jacketTarget.id,
                        assetId = jacketTarget.assetId!!,
                        name = jacketTarget.name,
                    ),
                ),
            ),
            wornAttachmentIds = emptySet(),
        )
        assertTrue(wornJacket.isWorn)
        assertEquals(SavedOutfitItemPrimaryAction.TAKE_OFF, wornJacket.primaryAction)
        assertTrue(wornJacket.canTakeOffOrDetach)
        assertTrue(wornJacket.canAdd)
        assertTrue(wornJacket.canWearReplace)

        // 3. Unworn mandatory body part -> primary WEAR (single-layer), no Add, cannot Take Off.
        val unwornShape = InventoryActionLogic.resolveSavedOutfitItemActions(
            state = state,
            item = shapeLink,
            wornWearables = emptyMap(),
            wornAttachmentIds = emptySet(),
        )
        assertFalse(unwornShape.isWorn)
        assertTrue(unwornShape.isMandatoryBodyPart)
        assertFalse(unwornShape.supportsLayering)
        assertEquals(SavedOutfitItemPrimaryAction.WEAR, unwornShape.primaryAction)
        assertFalse(unwornShape.canAdd)
        assertTrue(unwornShape.canWearReplace)
        assertFalse(unwornShape.canTakeOffOrDetach)

        // 4. Worn mandatory body parts (SHAPE, SKIN, HAIR, EYES) -> Take Off disabled, Remove from outfit allowed.
        for (mandatoryType in listOf(WearableType.SHAPE, WearableType.SKIN, WearableType.HAIR, WearableType.EYES)) {
            val target = InventoryItem(
                id = UUID.randomUUID(),
                parentId = bodyPartsId,
                name = "Base ${mandatoryType.label}",
                assetType = InventoryActionLogic.ASSET_BODY_PART,
                invType = 18,
                description = "",
                flags = mandatoryType.code,
                assetId = UUID.randomUUID(),
            )
            val link = InventoryItem(
                id = UUID.randomUUID(),
                parentId = outfitId,
                name = target.name,
                assetType = InventoryActionLogic.ASSET_LINK,
                invType = 18,
                description = "",
                flags = mandatoryType.code,
                assetId = target.id,
            )
            val bpState = state.copy(
                items = state.items + (bodyPartsId to listOf(target)) + (outfitId to listOf(link)),
            )
            val wornMandatory = InventoryActionLogic.resolveSavedOutfitItemActions(
                state = bpState,
                item = link,
                wornWearables = mapOf(
                    mandatoryType to listOf(
                        WornWearable(
                            wearableType = mandatoryType,
                            itemId = target.id,
                            assetId = target.assetId!!,
                            name = target.name,
                        ),
                    ),
                ),
                wornAttachmentIds = emptySet(),
            )
            assertTrue("${mandatoryType.label} should be worn", wornMandatory.isWorn)
            assertTrue("${mandatoryType.label} should be mandatory", wornMandatory.isMandatoryBodyPart)
            assertEquals(SavedOutfitItemPrimaryAction.TAKE_OFF, wornMandatory.primaryAction)
            assertFalse("${mandatoryType.label} must not allow Take Off", wornMandatory.canTakeOffOrDetach)
            assertFalse(wornMandatory.canAdd)
            assertFalse(wornMandatory.canWearReplace)
            assertTrue(wornMandatory.canRemoveFromOutfit)
        }

        // 5. Worn Physics (non-mandatory, single-layer) -> Take Off enabled, no layering.
        val wornPhysics = InventoryActionLogic.resolveSavedOutfitItemActions(
            state = state,
            item = physicsLink,
            wornWearables = mapOf(
                WearableType.PHYSICS to listOf(
                    WornWearable(
                        wearableType = WearableType.PHYSICS,
                        itemId = physicsTarget.id,
                        assetId = physicsTarget.assetId!!,
                        name = physicsTarget.name,
                    ),
                ),
            ),
            wornAttachmentIds = emptySet(),
        )
        assertTrue(wornPhysics.isWorn)
        assertFalse(wornPhysics.isMandatoryBodyPart)
        assertFalse(wornPhysics.supportsLayering)
        assertEquals(SavedOutfitItemPrimaryAction.TAKE_OFF, wornPhysics.primaryAction)
        assertTrue(wornPhysics.canTakeOffOrDetach)
        assertFalse(wornPhysics.canAdd)
        assertFalse(wornPhysics.canWearReplace)

        // 6. Unworn attachment link -> primary ADD, supports layering (Add + Wear/Replace).
        val unwornGlasses = InventoryActionLogic.resolveSavedOutfitItemActions(
            state = state,
            item = glassesLink,
            wornWearables = emptyMap(),
            wornAttachmentIds = emptySet(),
        )
        assertFalse(unwornGlasses.isWorn)
        assertTrue(unwornGlasses.isAttachment)
        assertTrue(unwornGlasses.supportsLayering)
        assertEquals(SavedOutfitItemPrimaryAction.ADD, unwornGlasses.primaryAction)
        assertTrue(unwornGlasses.canAdd)
        assertTrue(unwornGlasses.canWearReplace)
        assertFalse(unwornGlasses.canTakeOffOrDetach)

        // 7. Worn attachment link via wornAttachmentIds -> primary DETACH.
        val wornGlassesById = InventoryActionLogic.resolveSavedOutfitItemActions(
            state = state,
            item = glassesLink,
            wornWearables = emptyMap(),
            wornAttachmentIds = setOf(glassesTarget.id),
        )
        assertTrue(wornGlassesById.isWorn)
        assertEquals(SavedOutfitItemPrimaryAction.DETACH, wornGlassesById.primaryAction)
        assertTrue(wornGlassesById.canTakeOffOrDetach)
        assertTrue(wornGlassesById.canAdd)
        assertTrue(wornGlassesById.canWearReplace)

        // 8. Worn attachment link via COF link -> primary DETACH.
        val stateWithCofAttachment = state.copy(items = state.items + (cofId to listOf(cofGlassesLink)))
        val wornGlassesByCof = InventoryActionLogic.resolveSavedOutfitItemActions(
            state = stateWithCofAttachment,
            item = glassesLink,
            wornWearables = emptyMap(),
            wornAttachmentIds = emptySet(),
        )
        assertTrue(wornGlassesByCof.isWorn)
        assertEquals(SavedOutfitItemPrimaryAction.DETACH, wornGlassesByCof.primaryAction)

        // 9. Unsupported item (Notecard link) -> primary NONE, only Remove from outfit available.
        val unsupported = InventoryActionLogic.resolveSavedOutfitItemActions(
            state = state,
            item = notecardLink,
            wornWearables = emptyMap(),
            wornAttachmentIds = emptySet(),
        )
        assertFalse(unsupported.isWorn)
        assertFalse(unsupported.isWearable)
        assertFalse(unsupported.isAttachment)
        assertEquals(SavedOutfitItemPrimaryAction.NONE, unsupported.primaryAction)
        assertFalse(unsupported.canAdd)
        assertFalse(unsupported.canWearReplace)
        assertFalse(unsupported.canTakeOffOrDetach)
        assertTrue(unsupported.canRemoveFromOutfit)
        assertTrue(unsupported.hasOverflowActions)

        // 10. Non-link original wearable placed directly inside an outfit folder -> wearable actions allowed,
        // but canRemoveFromOutfit MUST be false so the original asset cannot be permanently deleted.
        val originalJacketInOutfit = jacketTarget.copy(parentId = outfitId)
        val originalWearableActions = InventoryActionLogic.resolveSavedOutfitItemActions(
            state = state,
            item = originalJacketInOutfit,
            wornWearables = emptyMap(),
            wornAttachmentIds = emptySet(),
        )
        assertTrue(originalWearableActions.isWearable)
        assertEquals(SavedOutfitItemPrimaryAction.ADD, originalWearableActions.primaryAction)
        assertTrue(originalWearableActions.canAdd)
        assertTrue(originalWearableActions.canWearReplace)
        assertFalse(originalWearableActions.canRemoveFromOutfit)
        assertTrue(originalWearableActions.hasOverflowActions)

        // 11. Non-link original non-wearable (e.g. Notecard) placed inside an outfit folder ->
        // no primary action, canRemoveFromOutfit is false, and hasOverflowActions is false.
        val originalNotecardInOutfit = notecardItem.copy(parentId = outfitId)
        val originalNonWearableActions = InventoryActionLogic.resolveSavedOutfitItemActions(
            state = state,
            item = originalNotecardInOutfit,
            wornWearables = emptyMap(),
            wornAttachmentIds = emptySet(),
        )
        assertFalse(originalNonWearableActions.isWearable)
        assertFalse(originalNonWearableActions.isAttachment)
        assertEquals(SavedOutfitItemPrimaryAction.NONE, originalNonWearableActions.primaryAction)
        assertFalse(originalNonWearableActions.canAdd)
        assertFalse(originalNonWearableActions.canWearReplace)
        assertFalse(originalNonWearableActions.canTakeOffOrDetach)
        assertFalse(originalNonWearableActions.canRemoveFromOutfit)
        assertFalse(originalNonWearableActions.hasOverflowActions)
    }

    @Test
    fun capabilitiesForEnablesFindOriginalOnItemAndFolderLinksIncludingCofTrashAndLibrary() {
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
        val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")
        val base = sampleState()

        val cofLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = cofId,
            name = "Worn Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = notecardItem.id,
        )
        val trashFolderLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            parentId = trashedSubfolderId,
            name = "Trashed Folder Link",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 0,
            description = "",
            assetId = nestedCustomId,
        )
        val libraryLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000003"),
            parentId = libRootId,
            name = "Library Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = landmarkItem.id,
            ownerId = libOwnerId,
        )

        val state = base.copy(
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
            folders = base.folders + mapOf(
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
            ),
            items = base.items + mapOf(
                cofId to listOf(cofLink),
                trashedSubfolderId to listOf(trashedItem, trashFolderLink),
                libRootId to listOf(libraryLink),
            ),
            loaded = base.loaded + setOf(cofId, libRootId),
        )

        // Regular items and folders do NOT expose Find Original.
        assertFalse(InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(notecardItem)).canFindOriginal)
        assertFalse(InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(requireNotNull(state.folders[nestedCustomId]))).canFindOriginal)

        // AT_LINK in Current Outfit enables Find Original while preserving SL protocol rules blocking share/copy/relink.
        val cofCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(cofLink))
        assertTrue(cofCaps.canFindOriginal)
        assertFalse(cofCaps.canShare)
        assertFalse(cofCaps.canCopy)
        assertFalse(cofCaps.canCreateLink)

        // AT_LINK_FOLDER in Trash enables Find Original while still blocking share/copy/relink.
        val trashCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(trashFolderLink))
        assertTrue(trashCaps.canFindOriginal)
        assertFalse(trashCaps.canShare)
        assertFalse(trashCaps.canCopy)
        assertFalse(trashCaps.canCreateLink)

        // Library link enables Find Original.
        val libCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(libraryLink))
        assertTrue(libCaps.canFindOriginal)
        assertFalse(libCaps.canShare)
        assertFalse(libCaps.canCopy)
        assertFalse(libCaps.canCreateLink)

        // Protocol share validation error for links outside Current Outfit/Trash remains unchanged.
        val regularLink = cofLink.copy(id = UUID.fromString("30000000-0000-4000-8000-000000000004"), parentId = customFolderId)
        assertEquals(
            "Inventory links cannot be shared directly.",
            InventoryActionLogic.shareValidationError(state, InventoryTarget.Item(regularLink)),
        )
    }

    @Test
    fun resolveFindOriginalHandlesChainedLinksFolderLinksLibraryUnloadedAndBrokenTargets() {
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
        val libSubId = UUID.fromString("00000000-0000-4000-8000-000000000105")
        val libOwnerId = UUID.fromString("11111111-1111-0000-8000-000100bba000")
        val base = sampleState()

        val libItem = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000001"),
            parentId = libSubId,
            name = "Starter Jacket",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 5,
            description = "",
            assetId = null,
            ownerId = libOwnerId,
        )
        val hop2Link = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000002"),
            parentId = customFolderId,
            name = "Link Hop 2",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = notecardItem.id,
        )
        val hop1Link = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000003"),
            parentId = cofId,
            name = "Link Hop 1",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = hop2Link.id,
        )
        val libItemLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000004"),
            parentId = cofId,
            name = "Starter Jacket Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = libItem.id,
        )
        val nestedFolderLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000005"),
            parentId = cofId,
            name = "Skyboxes Shortcut",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 0,
            description = "",
            assetId = nestedCustomId,
        )
        val rootChildFolderLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000006"),
            parentId = cofId,
            name = "Textures Shortcut",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 0,
            description = "",
            assetId = texturesId,
        )
        val libFolderLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000007"),
            parentId = cofId,
            name = "Library Outfits Shortcut",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 0,
            description = "",
            assetId = libSubId,
        )
        val missingTargetId = UUID.fromString("40000000-0000-4000-8000-000000000099")
        val danglingLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000008"),
            parentId = cofId,
            name = "Missing Item Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = missingTargetId,
        )
        val cycleAId = UUID.fromString("40000000-0000-4000-8000-00000000000a")
        val cycleBId = UUID.fromString("40000000-0000-4000-8000-00000000000b")
        val cycleA = InventoryItem(
            id = cycleAId,
            parentId = cofId,
            name = "Cycle A",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = cycleBId,
        )
        val cycleB = InventoryItem(
            id = cycleBId,
            parentId = cofId,
            name = "Cycle B",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = cycleAId,
        )
        val brokenFolderLink = InventoryItem(
            id = UUID.fromString("40000000-0000-4000-8000-000000000009"),
            parentId = cofId,
            name = "Purged Folder Link",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 0,
            description = "",
            assetId = UUID.fromString("99999999-0000-4000-8000-000000000099"),
        )

        val partialState = base.copy(
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
            folders = base.folders + mapOf(
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
                libSubId to InventoryFolder(libSubId, libRootId, "Starter Outfits", 5, 1),
            ),
            items = base.items + mapOf(
                customFolderId to listOf(hop2Link),
                cofId to listOf(hop1Link, libItemLink, nestedFolderLink, rootChildFolderLink, libFolderLink, danglingLink, cycleA, cycleB, brokenFolderLink),
                libSubId to listOf(libItem),
            ),
            loaded = base.loaded + setOf(cofId, customFolderId, libRootId, libSubId),
        )
        val fullyLoadedState = partialState.copy(loaded = partialState.folders.keys)

        // Chained AT_LINK -> AT_LINK -> real item resolves to the final original item and parent path.
        assertEquals(
            FindOriginalResolution.Resolved(
                targetId = notecardItem.id,
                isFolder = false,
                isLibrary = false,
                navigationPath = listOf(customFolderId, nestedCustomId),
            ),
            InventoryActionLogic.resolveFindOriginal(partialState, hop1Link),
        )

        // Link to a Library item flags isLibrary = true and computes Library path.
        assertEquals(
            FindOriginalResolution.Resolved(
                targetId = libItem.id,
                isFolder = false,
                isLibrary = true,
                navigationPath = listOf(libSubId),
            ),
            InventoryActionLogic.resolveFindOriginal(partialState, libItemLink),
        )

        // Folder link to nested folder navigates to its parent folder so the folder row can be highlighted.
        assertEquals(
            FindOriginalResolution.Resolved(
                targetId = nestedCustomId,
                isFolder = true,
                isLibrary = false,
                navigationPath = listOf(customFolderId),
            ),
            InventoryActionLogic.resolveFindOriginal(partialState, nestedFolderLink),
        )

        // Folder link whose parent is root opens root (empty navigationPath) so the folder row is visible.
        assertEquals(
            FindOriginalResolution.Resolved(
                targetId = texturesId,
                isFolder = true,
                isLibrary = false,
                navigationPath = emptyList(),
            ),
            InventoryActionLogic.resolveFindOriginal(partialState, rootChildFolderLink),
        )

        // Folder link to Library subfolder switches to Library root (empty libraryPath) with isLibrary = true.
        assertEquals(
            FindOriginalResolution.Resolved(
                targetId = libSubId,
                isFolder = true,
                isLibrary = true,
                navigationPath = emptyList(),
            ),
            InventoryActionLogic.resolveFindOriginal(partialState, libFolderLink),
        )

        // Unloaded target while folders remain unloaded returns NotYetLoaded.
        assertEquals(
            FindOriginalResolution.NotYetLoaded(targetId = missingTargetId, isFolder = false),
            InventoryActionLogic.resolveFindOriginal(partialState, danglingLink),
        )

        // Same missing target once all folders are loaded returns Broken.
        assertEquals(
            FindOriginalResolution.Broken(targetId = missingTargetId, isFolder = false),
            InventoryActionLogic.resolveFindOriginal(fullyLoadedState, danglingLink),
        )

        // Cyclic link always returns Broken even when unloaded folders remain.
        assertEquals(
            FindOriginalResolution.Broken(targetId = cycleBId, isFolder = false),
            InventoryActionLogic.resolveFindOriginal(partialState, cycleA),
        )

        // Purged folder link returns Broken.
        assertEquals(
            FindOriginalResolution.Broken(targetId = brokenFolderLink.assetId, isFolder = true),
            InventoryActionLogic.resolveFindOriginal(partialState, brokenFolderLink),
        )

        // resolveRevealTargetById works for direct items, links, unloaded UUIDs, and purged UUIDs.
        assertEquals(
            FindOriginalResolution.Resolved(
                targetId = notecardItem.id,
                isFolder = false,
                isLibrary = false,
                navigationPath = listOf(customFolderId, nestedCustomId),
            ),
            InventoryActionLogic.resolveRevealTargetById(partialState, hop1Link.id),
        )
        assertEquals(
            FindOriginalResolution.NotYetLoaded(targetId = missingTargetId, isFolder = false),
            InventoryActionLogic.resolveRevealTargetById(partialState, missingTargetId),
        )
        assertEquals(
            FindOriginalResolution.Broken(targetId = missingTargetId, isFolder = false),
            InventoryActionLogic.resolveRevealTargetById(fullyLoadedState, missingTargetId),
        )
    }

    @Test
    fun chipFilterSelectionActiveFilterCountTracksCategoryExtraTypesPermissionsAndTrash() {
        val empty = InventoryChipFilterSelection()
        assertEquals(0, empty.activeFilterCount)
        assertFalse(empty.hasActiveFilters)

        val withCategory = empty.selectAssetFilter(InventoryAssetFilter.CLOTHING)
        assertEquals(1, withCategory.activeFilterCount)
        assertTrue(withCategory.hasActiveFilters)

        // Switching from category to extra asset type replaces category with the extra type (still 1).
        val withSingleExtra = withCategory.toggleExtraAssetType(InventoryActionLogic.ASSET_SCRIPT)
        assertEquals(InventoryAssetFilter.ALL, withSingleExtra.filterState.assetFilter)
        assertEquals(1, withSingleExtra.activeFilterCount)

        // Adding a second extra type increases the count to 2.
        val withTwoExtras = withSingleExtra.toggleExtraAssetType(InventoryActionLogic.ASSET_SOUND)
        assertEquals(2, withTwoExtras.activeFilterCount)

        // Adding permission filters and includeTrash adds each active rule.
        val combined = withTwoExtras.copy(
            filterState = withTwoExtras.filterState.copy(
                permissionFilters = setOf(
                    InventoryPermissionFilter.COPYABLE,
                    InventoryPermissionFilter.MODIFIABLE,
                ),
                includeTrash = true,
            ),
        )
        assertEquals(5, combined.activeFilterCount)
        assertTrue(combined.hasActiveFilters)

        // Selecting a category clears extra types while preserving permissions and includeTrash.
        val categoryWithPermsAndTrash = combined.selectAssetFilter(InventoryAssetFilter.SETTINGS)
        assertEquals(4, categoryWithPermsAndTrash.activeFilterCount)

        // Selecting ALL clears category while keeping permissions (2) and includeTrash (1).
        val permsAndTrashOnly = categoryWithPermsAndTrash.selectAssetFilter(InventoryAssetFilter.ALL)
        assertEquals(3, permsAndTrashOnly.activeFilterCount)

        // Only includeTrash active counts as 1.
        val trashOnly = InventoryChipFilterSelection(
            filterState = InventoryFilterState(includeTrash = true),
        )
        assertEquals(1, trashOnly.activeFilterCount)
        assertTrue(trashOnly.hasActiveFilters)
    }

    @Test
    fun lostAndFoundCapabilitiesAndTabContextEnableEmptyOnlyOnPersonalDirectViewAndKeepBulkDeleteProtected() {
        val lostAndFoundId = UUID.fromString("00000000-0000-4000-8000-000000000010")
        val lostAndFoundSubfolderId = UUID.fromString("00000000-0000-4000-8000-000000000110")
        val libraryRootId = UUID.fromString("00000000-0000-4000-8000-000000000900")
        val libraryLostAndFoundId = UUID.fromString("00000000-0000-4000-8000-000000000910")

        val base = sampleState()
        val lostAndFoundFolder = InventoryFolder(lostAndFoundId, rootId, "Lost And Found", 16, 1)
        val lostAndFoundSubfolder = InventoryFolder(lostAndFoundSubfolderId, lostAndFoundId, "Returned Builds", -1, 1)
        val libraryRootFolder = InventoryFolder(libraryRootId, null, "Library", 8, 1)
        val libraryLostAndFoundFolder = InventoryFolder(libraryLostAndFoundId, libraryRootId, "Lost And Found", 16, 1)

        val state = base.copy(
            libraryRootId = libraryRootId,
            folders = base.folders + mapOf(
                lostAndFoundId to lostAndFoundFolder,
                lostAndFoundSubfolderId to lostAndFoundSubfolder,
                libraryRootId to libraryRootFolder,
                libraryLostAndFoundId to libraryLostAndFoundFolder,
            ),
            loaded = base.loaded + setOf(lostAndFoundId, lostAndFoundSubfolderId, libraryRootId, libraryLostAndFoundId),
        )

        // Personal Lost And Found root exposes Empty Lost and Found with confirmation while staying protected.
        val personalCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(lostAndFoundFolder))
        assertTrue(personalCaps.isProtectedSystemFolder)
        assertFalse(personalCaps.isTrashRootFolder)
        assertTrue(personalCaps.isLostAndFoundRootFolder)
        assertTrue(personalCaps.canEmptyLostAndFoundWithConfirm)
        assertFalse(personalCaps.canEmptyTrashWithConfirm)
        assertTrue(personalCaps.canCreateSubfolder)
        assertFalse(personalCaps.canRename)
        assertFalse(personalCaps.canMove)
        assertFalse(personalCaps.canMoveToTrash)
        assertFalse(personalCaps.canDeletePermanentlyWithConfirm)

        // Subfolder inside Lost And Found is not the Lost And Found root.
        val subfolderCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(lostAndFoundSubfolder))
        assertFalse(subfolderCaps.isLostAndFoundRootFolder)
        assertFalse(subfolderCaps.canEmptyLostAndFoundWithConfirm)

        // Library folder with typeDefault == 16 must never expose Empty Lost and Found.
        val libraryCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(libraryLostAndFoundFolder))
        assertTrue(libraryCaps.isProtectedSystemFolder)
        assertFalse(libraryCaps.isLostAndFoundRootFolder)
        assertFalse(libraryCaps.canEmptyLostAndFoundWithConfirm)

        // Regular folders and Trash must not expose Empty Lost and Found.
        val trashCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(state.folders[trashId]!!))
        assertFalse(trashCaps.isLostAndFoundRootFolder)
        assertFalse(trashCaps.canEmptyLostAndFoundWithConfirm)
        val customCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(state.folders[customFolderId]!!))
        assertFalse(customCaps.isLostAndFoundRootFolder)
        assertFalse(customCaps.canEmptyLostAndFoundWithConfirm)

        // Bulk delete protection must still block deleting Lost And Found.
        assertTrue(InventoryActionLogic.isProtectedForBulkDelete(state, lostAndFoundFolder))

        // Tab context enables canEmptyLostAndFound (and preserves canCreateInFolder) in direct ALL folder view.
        val directVisible = InventoryVisibleEntries(
            isGlobalSearch = false,
            folders = listOf(lostAndFoundSubfolder),
            items = emptyList(),
            isRecentView = false,
        )
        val directCtx = InventoryActionLogic.resolveTabFolderContext(
            state = state,
            tab = InventoryTab.ALL,
            allTabFolderId = lostAndFoundId,
            visible = directVisible,
        )
        assertTrue(directCtx.isLostAndFoundRoot)
        assertTrue(directCtx.canEmptyLostAndFound)
        assertFalse(directCtx.canEmptyTrash)
        assertTrue(directCtx.canCreateInFolder)

        // Hidden during global search.
        val searchCtx = InventoryActionLogic.resolveTabFolderContext(
            state = state,
            tab = InventoryTab.ALL,
            allTabFolderId = lostAndFoundId,
            visible = directVisible.copy(isGlobalSearch = true),
        )
        assertTrue(searchCtx.isLostAndFoundRoot)
        assertFalse(searchCtx.canEmptyLostAndFound)

        // Hidden during recent view.
        val recentCtx = InventoryActionLogic.resolveTabFolderContext(
            state = state,
            tab = InventoryTab.RECENT,
            allTabFolderId = lostAndFoundId,
            visible = directVisible.copy(isRecentView = true),
        )
        assertFalse(recentCtx.isLostAndFoundRoot)
        assertFalse(recentCtx.canEmptyLostAndFound)

        // Excluded for library Lost And Found folder.
        val libCtx = InventoryActionLogic.resolveTabFolderContext(
            state = state,
            tab = InventoryTab.LIBRARY,
            allTabFolderId = libraryLostAndFoundId,
            visible = directVisible,
        )
        assertFalse(libCtx.isLostAndFoundRoot)
        assertFalse(libCtx.canEmptyLostAndFound)
    }

    @Test
    fun canEditInventoryItemEnforcesModifyPermissionTrashLibraryAndLinkResolution() {
        val libraryRootId = UUID.fromString("00000000-0000-4000-8000-0000000000f0")
        val libraryNotesId = UUID.fromString("00000000-0000-4000-8000-0000000000f1")
        val libraryOwnerId = UUID.fromString("00000000-0000-4000-8000-0000000000ff")
        val base = sampleState()

        val editableNotecard = notecardItem.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = notecardsId,
            ownerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_MODIFY or InventoryPermissions.PERM_TRANSFER,
        )
        val noModifyNotecard = editableNotecard.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            name = "No-Mod Guide",
            ownerMask = InventoryPermissions.PERM_COPY or InventoryPermissions.PERM_TRANSFER,
        )
        val libraryNotecard = editableNotecard.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000003"),
            parentId = libraryNotesId,
            ownerId = libraryOwnerId,
            name = "Welcome Library Note",
        )
        val trashedNotecard = editableNotecard.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000004"),
            parentId = trashedSubfolderId,
            name = "Old Note In Trash",
        )
        val resolvedModLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000005"),
            parentId = customFolderId,
            name = "Link to Editable Note",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 7,
            description = "",
            assetId = editableNotecard.id,
        )
        val resolvedNoModLink = resolvedModLink.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000006"),
            name = "Link to No-Mod Note",
            assetId = noModifyNotecard.id,
        )
        val resolvedLibraryLink = resolvedModLink.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000007"),
            name = "Link to Library Note",
            assetId = libraryNotecard.id,
        )
        val resolvedTrashTargetLink = resolvedModLink.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000008"),
            name = "Link to Trashed Note",
            assetId = trashedNotecard.id,
        )
        val trashedLinkToEditable = resolvedModLink.copy(
            id = UUID.fromString("30000000-0000-4000-8000-000000000009"),
            parentId = trashId,
            name = "Trashed Link to Editable Note",
            assetId = editableNotecard.id,
        )
        val unresolvedLink = resolvedModLink.copy(
            id = UUID.fromString("30000000-0000-4000-8000-00000000000a"),
            name = "Unresolved Link",
            assetId = UUID.fromString("30000000-0000-4000-8000-000000000099"),
        )

        val state = base.copy(
            libraryRootId = libraryRootId,
            libraryOwnerId = libraryOwnerId,
            folders = base.folders + mapOf(
                libraryRootId to InventoryFolder(libraryRootId, null, "Library", 8, 1),
                libraryNotesId to InventoryFolder(libraryNotesId, libraryRootId, "Notecards", 7, 1),
            ),
            items = base.items + mapOf(
                notecardsId to listOf(editableNotecard, noModifyNotecard),
                libraryNotesId to listOf(libraryNotecard),
                trashedSubfolderId to listOf(trashedItem, trashedNotecard),
                trashId to listOf(trashedLinkToEditable),
                customFolderId to listOf(
                    resolvedModLink,
                    resolvedNoModLink,
                    resolvedLibraryLink,
                    resolvedTrashTargetLink,
                    unresolvedLink,
                ),
            ),
            loaded = base.loaded + setOf(notecardsId, libraryNotesId, trashId, customFolderId),
        )

        assertTrue(InventoryActionLogic.canEditInventoryItem(state, editableNotecard))
        assertTrue(InventoryActionLogic.canEditInventoryItem(state, resolvedModLink))

        assertFalse(InventoryActionLogic.canEditInventoryItem(state, noModifyNotecard))
        assertFalse(InventoryActionLogic.canEditInventoryItem(state, libraryNotecard))
        assertFalse(InventoryActionLogic.canEditInventoryItem(state, trashedNotecard))
        assertFalse(InventoryActionLogic.canEditInventoryItem(state, resolvedNoModLink))
        assertFalse(InventoryActionLogic.canEditInventoryItem(state, resolvedLibraryLink))
        assertFalse(InventoryActionLogic.canEditInventoryItem(state, resolvedTrashTargetLink))
        assertFalse(InventoryActionLogic.canEditInventoryItem(state, trashedLinkToEditable))
        assertFalse(InventoryActionLogic.canEditInventoryItem(state, unresolvedLink))
    }
}
