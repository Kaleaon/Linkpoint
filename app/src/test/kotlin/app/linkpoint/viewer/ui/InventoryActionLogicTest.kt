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
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui/InfoScreens.kt"),
        )
        val infoSrc = candidates.firstOrNull { it.exists() }?.readText()
            ?: error("Could not locate InfoScreens.kt")
        assertTrue(
            "InventoryScreen must compute isInCurrentOutfitSubtree",
            infoSrc.contains("val isInCurrentOutfitSubtree = inv.isCurrentOutfitFolder(current)"),
        )
        assertTrue(
            "InventoryScreen toolbar creation buttons must be gated on !isInCurrentOutfitSubtree",
            infoSrc.contains("else if (!visible.isGlobalSearch && !visible.isRecentView && !isInTrashSubtree && !isInCurrentOutfitSubtree)"),
        )
        assertTrue(
            "InventoryScreen folder outfit banner must be gated on !isInCurrentOutfitSubtree",
            infoSrc.contains("if (wearableCountInFolder > 0 && !isInTrashSubtree && !isInCurrentOutfitSubtree)"),
        )
    }
}
