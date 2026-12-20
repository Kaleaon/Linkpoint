package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class InventoryRefreshUiTest {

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
    fun inventoryScreenToolbarExposesAccessibleManualRefreshForLoadedFolders() {
        val infoSrc = readAppSource("app/linkpoint/viewer/ui/InfoScreens.kt")

        assertTrue("Refresh button must declare testTag(\"inventory_refresh\")", infoSrc.contains("testTag(\"inventory_refresh\")"))
        assertTrue("Refresh button must use Icons.Filled.Refresh", infoSrc.contains("Icons.Filled.Refresh"))
        assertTrue(
            "Refresh button must have accessible contentDescription",
            infoSrc.contains("contentDescription = stringResource(R.string.commerce_linden_payment_modal_refresh)"),
        )
        assertTrue("Refresh button must enforce 48dp minimum touch target", infoSrc.contains("defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)"))
        assertTrue("Refresh button must increment forceRefreshNonce", infoSrc.contains("forceRefreshNonce++"))
        assertTrue(
            "LaunchedEffect must invoke fetchInventoryFolder(current, force = isForcedRefresh)",
            infoSrc.contains("fetchInventoryFolder(current, force = isForcedRefresh)"),
        )
        assertTrue(
            "LaunchedEffect must bypass current in inv.loaded when forced",
            infoSrc.contains("if (!isForcedRefresh && current in inv.loaded)"),
        )
    }

    @Test
    fun inventoryFolderEffectsKeyOnLoadedMembershipToRefreshStaleOpenFolders() {
        val infoSrc = readAppSource("app/linkpoint/viewer/ui/InfoScreens.kt")

        assertTrue(
            "Inventory browser LaunchedEffect must key on current in inv.loaded",
            infoSrc.contains("LaunchedEffect(current, current in inv.loaded, inventoryLoadAttempt, forceRefreshNonce)"),
        )
        assertTrue(
            "Inbox/Worn tab LaunchedEffect must key on inv.loaded membership",
            infoSrc.contains(
                "LaunchedEffect(filterState.tab, eagerTabTargetFolderId, eagerTabTargetFolderId != null && eagerTabTargetFolderId in inv.loaded)",
            ),
        )
    }

    @Test
    fun forceRefreshingLoadedFolderUpdatesDisplayedItemsAndCounts() {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
        val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000006")
        val existingItem = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000001"),
            parentId = objectsId,
            name = "Existing Box",
            assetType = 6,
            invType = 6,
            description = "",
            assetId = UUID.fromString("20000000-0000-4000-8000-000000000001"),
        )
        val newlyFetchedItem = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000002"),
            parentId = objectsId,
            name = "Remote Scripted Gift",
            assetType = 6,
            invType = 6,
            description = "",
            assetId = UUID.fromString("20000000-0000-4000-8000-000000000002"),
        )
        val beforeRefresh = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                objectsId to InventoryFolder(objectsId, rootId, "Objects", 6, 1, descendents = 1),
            ),
            items = mapOf(objectsId to listOf(existingItem)),
            loaded = setOf(rootId, objectsId),
        )
        val beforeVisible = InventoryActionLogic.resolveVisibleEntries(beforeRefresh, objectsId, "")
        assertEquals(1, beforeVisible.items.size)

        val afterRefresh = beforeRefresh.copy(
            folders = beforeRefresh.folders + (objectsId to InventoryFolder(objectsId, rootId, "Objects", 6, 2, descendents = 2)),
            items = beforeRefresh.items + (objectsId to listOf(existingItem, newlyFetchedItem)),
            loaded = beforeRefresh.loaded + objectsId,
        )
        val afterVisible = InventoryActionLogic.resolveVisibleEntries(afterRefresh, objectsId, "")
        assertEquals(2, afterVisible.items.size)
        assertEquals(listOf("Existing Box", "Remote Scripted Gift"), afterVisible.items.map { it.name })
    }

    @Test
    fun unrelatedSubfolderUpdatesDoNotRestartInboxOrWornTabEagerLoad() {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
        val inboxId = UUID.fromString("00000000-0000-4000-8000-000000000050")
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val crawledSubfolderId = UUID.fromString("00000000-0000-4000-8000-000000000099")

        val beforeCrawl = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                inboxId to InventoryFolder(inboxId, rootId, "Received Items", 50, 1),
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            ),
            items = emptyMap(),
            loaded = setOf(rootId),
        )
        val afterCrawlAddsSubfolder = beforeCrawl.copy(
            folders = beforeCrawl.folders + (
                crawledSubfolderId to InventoryFolder(crawledSubfolderId, rootId, "Discovered Subfolder", -1, 1)
                ),
        )

        assertEquals(
            inboxId,
            InventoryActionLogic.eagerLoadTargetFolderId(beforeCrawl, InventoryTab.INBOX),
        )
        assertEquals(
            InventoryActionLogic.eagerLoadTargetFolderId(beforeCrawl, InventoryTab.INBOX),
            InventoryActionLogic.eagerLoadTargetFolderId(afterCrawlAddsSubfolder, InventoryTab.INBOX),
        )
        assertEquals(
            cofId,
            InventoryActionLogic.eagerLoadTargetFolderId(beforeCrawl, InventoryTab.WORN),
        )
        assertEquals(
            InventoryActionLogic.eagerLoadTargetFolderId(beforeCrawl, InventoryTab.WORN),
            InventoryActionLogic.eagerLoadTargetFolderId(afterCrawlAddsSubfolder, InventoryTab.WORN),
        )
        assertEquals(
            null,
            InventoryActionLogic.eagerLoadTargetFolderId(beforeCrawl, InventoryTab.ALL),
        )

        val infoSrc = readAppSource("app/linkpoint/viewer/ui/InfoScreens.kt")
        assertTrue(
            "Eager tab load must key on filterState.tab, resolved eagerTabTargetFolderId, and inv.loaded membership",
            infoSrc.contains(
                "LaunchedEffect(filterState.tab, eagerTabTargetFolderId, eagerTabTargetFolderId != null && eagerTabTargetFolderId in inv.loaded)",
            ),
        )
        assertTrue(
            "Eager tab load must not key directly on inv.folders",
            !infoSrc.contains("LaunchedEffect(filterState.tab, inv.folders"),
        )
    }

    @Test
    fun itemRowWiresAttachedStatusSubtitleTintingAndWornTabAttachments() {
        val infoSrc = readAppSource("app/linkpoint/viewer/ui/InfoScreens.kt")

        assertTrue(
            "InventoryScreen must pass wornAttachmentIds into resolveVisibleEntries",
            infoSrc.contains("wornAttachmentIds = wornAttachmentIds"),
        )
        assertTrue(
            "InventoryScreen must pass isAttached to ItemRow via InventoryActionLogic.isItemAttached",
            infoSrc.contains("isAttached = InventoryActionLogic.isItemAttached(i, inv, wornAttachmentIds)"),
        )
        assertTrue(
            "ItemRow must accept isAttached parameter",
            infoSrc.contains("isAttached: Boolean = false"),
        )
        assertTrue(
            "ItemRow must combine wornWearable and isAttached into isWorn",
            infoSrc.contains("val isWorn = wornWearable != null || isAttached"),
        )
        assertTrue(
            "ItemRow must include isAttached in subtitle remember keys",
            infoSrc.contains("remember(item, inv, showLocation, relativeAge, wornWearable, isAttached, wornLayerLabel, resolvedWearableLabel)"),
        )
        assertTrue(
            "ItemRow must format attached items with Attached subtitle prefix",
            infoSrc.contains("append(\"Attached · \")"),
        )
        assertTrue(
            "ItemRow must render compact Attached badge on attached rows",
            infoSrc.contains("testTag(\"inventory_item_attached_badge\")"),
        )
        assertTrue(
            "ItemRow must tint supporting text and leading icons using isWorn",
            infoSrc.contains("if (isWorn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant"),
        )
    }

    @Test
    fun inventoryScreenBindsToolbarUploadOutfitAndRetryToTabFolderContext() {
        val infoSrc = readAppSource("app/linkpoint/viewer/ui/InfoScreens.kt")

        assertTrue(
            "InventoryScreen must compute tabContext via InventoryActionLogic.resolveTabFolderContext",
            infoSrc.contains("InventoryActionLogic.resolveTabFolderContext("),
        )
        assertTrue(
            "Toolbar refresh must bind to tabContext.manualRefreshFolderId",
            infoSrc.contains("val manualRefreshFolderId = tabContext.manualRefreshFolderId"),
        )
        assertTrue(
            "Toolbar Empty Trash must bind to tabContext.canEmptyTrash",
            infoSrc.contains("if (tabContext.canEmptyTrash)"),
        )
        assertTrue(
            "Toolbar creation buttons must bind to tabContext.canCreateInFolder",
            infoSrc.contains("else if (tabContext.canCreateInFolder)"),
        )
        assertTrue(
            "Unified create menu must target tabContext.actionFolderId",
            infoSrc.contains("folderId = actionFolderId"),
        )
        assertTrue(
            "New Folder must target the create menu folderId",
            infoSrc.contains("createFolderParentId = folderId"),
        )
        assertTrue(
            "AssetUploadScreen must receive tab-scoped uploadFolderId",
            infoSrc.contains("initialFolderId = uploadFolderId"),
        )
        assertTrue(
            "Unloaded folder refresh must bind to tabContext.unloadedRefreshFolderId",
            infoSrc.contains("val unloadedRefreshFolderId = tabContext.unloadedRefreshFolderId"),
        )
        assertTrue(
            "Outfit chips must target tabContext.actionFolderId and actionFolder name",
            infoSrc.contains("val folderName = tabContext.actionFolder?.name ?: folderFallbackName") &&
                infoSrc.contains("wearOutfitFolderResult(outfitFolderId, replace = true)") &&
                infoSrc.contains("wearOutfitFolderResult(outfitFolderId, replace = false)"),
        )
        assertTrue(
            "InventoryScreen must track lastFailedRefreshFolderId for tab-scoped retries",
            infoSrc.contains("var lastFailedRefreshFolderId by remember { mutableStateOf<UUID?>(null) }") &&
                infoSrc.contains("lastFailedRefreshFolderId = folderId") &&
                infoSrc.contains("lastFailedRefreshFolderId = targetFolderId") &&
                infoSrc.contains("if (failedFolderId != null && failedFolderId != current)"),
        )
    }
}
