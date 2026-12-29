package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class RemoveOutfitFolderUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000201")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000202")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000203")
    private val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000204")
    private val linkedFolderId = UUID.fromString("00000000-0000-4000-8000-000000000205")

    private fun sampleInventoryState(): InventoryState {
        val root = InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1)
        val cof = InventoryFolder(cofId, rootId, "Current Outfit", 46, 1)
        val myOutfits = InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1)
        val outfitFolder = InventoryFolder(outfitFolderId, myOutfitsId, "Winter Accessories", 47, 1)
        val linkedFolder = InventoryFolder(linkedFolderId, rootId, "HUD Pack", -1, 1)
        val jacket = InventoryItem(
            id = UUID.randomUUID(),
            parentId = outfitFolderId,
            name = "Wool Scarf",
            description = "",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            flags = WearableType.JACKET.code,
            assetId = UUID.randomUUID(),
        )
        return InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to root,
                cofId to cof,
                myOutfitsId to myOutfits,
                outfitFolderId to outfitFolder,
                linkedFolderId to linkedFolder,
            ),
            items = mapOf(
                outfitFolderId to listOf(jacket),
                linkedFolderId to emptyList(),
            ),
            loaded = setOf(rootId, cofId, myOutfitsId, outfitFolderId, linkedFolderId),
        )
    }

    private fun setSessionInventory(session: app.linkpoint.core.ViewerSession, state: InventoryState) {
        val field = app.linkpoint.core.ViewerSession::class.java.getDeclaredField("_inventory")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as kotlinx.coroutines.flow.MutableStateFlow<InventoryState>
        flow.value = state
    }

    private fun setConnectionState(session: app.linkpoint.core.ViewerSession, state: ConnectionState) {
        val field = app.linkpoint.core.ViewerSession::class.java.getDeclaredField("_state")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as kotlinx.coroutines.flow.MutableStateFlow<ConnectionState>
        flow.value = state
    }

    @Test
    fun executeOutfitRemoveActionFormatsOutcomesAndRethrowsCancellation() = runBlocking {
        val success = executeOutfitRemoveAction("Winter Accessories") {
            OutfitActionResult.Success(itemCount = 3, detail = "Removed 3 items from \"Winter Accessories\"")
        }
        assertEquals(OutfitStatusMessage("Removed 3 items from \"Winter Accessories\"", isError = false), success)

        val notWorn = executeOutfitRemoveAction("Winter Accessories") {
            OutfitActionResult.NotWorn("No items from \"Winter Accessories\" are currently worn.")
        }
        assertFalse(notWorn.isError)
        assertEquals("No items from \"Winter Accessories\" are currently worn.", notWorn.text)

        val blocked = executeOutfitRemoveAction("Winter Accessories") {
            OutfitActionResult.BlockedByRlva("All worn items from \"Winter Accessories\" are restricted by RLVa (2 locked)")
        }
        assertTrue(blocked.isError)
        assertTrue(blocked.text.contains("RLVa"))

        val ioError = executeOutfitRemoveAction("Winter Accessories", fallbackError = "Could not remove Winter Accessories") {
            throw IOException("")
        }
        assertEquals(OutfitStatusMessage("Could not remove Winter Accessories", isError = true), ioError)

        try {
            executeOutfitRemoveAction("Winter Accessories") {
                throw CancellationException("cancelled")
            }
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // Expected.
        }
    }

    @Test
    fun savedOutfitCardRendersRemoveChipWith48dpTargetAndEntityLabel() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val inv = sampleInventoryState()
        val folder = inv.folders[outfitFolderId]!!
        var removeClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SavedOutfitLookbookCard(
                    host = host,
                    inv = inv,
                    folder = folder,
                    isActiveOutfit = false,
                    isPinned = false,
                    isExpanded = false,
                    isLoadingContents = false,
                    thumbnailRevision = 0L,
                    onToggleExpand = {},
                    onTogglePin = {},
                    onRefreshThumbnail = {},
                    onWear = {},
                    onAdd = {},
                    onRemove = { removeClicks++ },
                    onRename = {},
                    onDelete = {},
                )
            }
        }
        composeRule.waitForIdle()

        val removeChip = composeRule.onNodeWithTag("outfit_remove_${folder.id}")
        val _ = removeChip.assertIsDisplayed()
        val _ = removeChip.assertHeightIsAtLeast(48.dp)
        val _ = removeChip.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ContentDescription,
                listOf("Remove, Winter Accessories"),
            ),
        )
        val _ = removeChip.performClick()
        assertEquals(1, removeClicks)
    }

    @Test
    fun inventoryFolderActionBarDisplaysRemoveChipWith48dpTarget() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleInventoryState())
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // Navigate into My Outfits -> Winter Accessories
        val _ = composeRule.onNodeWithText("My Outfits").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Winter Accessories").performClick()
        composeRule.waitForIdle()

        val removeChip = composeRule.onNodeWithTag("inventory_remove_current_folder")
        val _ = removeChip.assertIsDisplayed()
        val _ = removeChip.assertHeightIsAtLeast(48.dp)
        val _ = removeChip.assert(
            SemanticsMatcher.expectValue(
                SemanticsProperties.ContentDescription,
                listOf("Remove from Current Outfit, Winter Accessories"),
            ),
        )
    }

    @Test
    fun inventoryActionBottomSheetDisplaysRemoveFromCurrentOutfitForFolder() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val inv = sampleInventoryState()
        val folder = inv.folders[outfitFolderId]!!
        val removedFolders = mutableListOf<UUID>()
        setConnectionState(host.session, ConnectionState.CONNECTED)

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    InventoryActionBottomSheet(
                        target = InventoryTarget.Folder(folder),
                        inv = inv,
                        host = host,
                        onDismiss = {},
                        onPrimaryLandmarkTeleport = {},
                        onPrimaryReadNotecard = {},
                        onPreviewTexture = {},
                        onEditNotecard = {},
                        onNewNotecard = {},
                        onWearFolderOutfit = { _, _ -> },
                        onRemoveFolderOutfit = { removedFolders += it.id },
                        onOpenAttachmentPicker = {},
                        onOutfitNotice = {},
                        onOutfitError = {},
                        onUnpackBox = {},
                        onRezItem = {},
                        onAddAnimationToAo = {},
                        onCreateSubfolder = {},
                        onRename = {},
                        onMove = {},
                        onCopy = {},
                        onShare = {},
                        onProperties = {},
                        onCreateLink = {},
                        onRestoreFromTrash = {},
                        onMoveToTrash = {},
                        onDeletePermanentlyRequest = {},
                        onEmptyTrashRequest = {},
                    )
                }
            }
            composeRule.waitForIdle()

            val removeRow = composeRule.onNodeWithTag("inventory_sheet_remove_folder")
            val _ = removeRow.assertIsDisplayed()
            val _ = removeRow.assertHeightIsAtLeast(48.dp)
            val _ = removeRow.assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("Remove from Current Outfit, Winter Accessories"),
                ),
            )
            val _ = removeRow.performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            assertEquals(listOf(outfitFolderId), removedFolders)
        } finally {
            setConnectionState(host.session, ConnectionState.DISCONNECTED)
        }
    }

    @Test
    fun inventoryActionBottomSheetDisplaysRemoveFromCurrentOutfitForLinkedFolder() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val inv = sampleInventoryState()
        val linkedFolder = inv.folders[linkedFolderId]!!
        val linkFolderItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "HUD Pack Link",
            description = "",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            assetId = linkedFolderId,
        )
        val removedFolders = mutableListOf<UUID>()
        setConnectionState(host.session, ConnectionState.CONNECTED)

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    InventoryActionBottomSheet(
                        target = InventoryTarget.Item(linkFolderItem),
                        inv = inv,
                        host = host,
                        onDismiss = {},
                        onPrimaryLandmarkTeleport = {},
                        onPrimaryReadNotecard = {},
                        onPreviewTexture = {},
                        onEditNotecard = {},
                        onNewNotecard = {},
                        onWearFolderOutfit = { _, _ -> },
                        onRemoveFolderOutfit = { removedFolders += it.id },
                        onOpenAttachmentPicker = {},
                        onOutfitNotice = {},
                        onOutfitError = {},
                        onUnpackBox = {},
                        onRezItem = {},
                        onAddAnimationToAo = {},
                        onCreateSubfolder = {},
                        onRename = {},
                        onMove = {},
                        onCopy = {},
                        onShare = {},
                        onProperties = {},
                        onCreateLink = {},
                        onRestoreFromTrash = {},
                        onMoveToTrash = {},
                        onDeletePermanentlyRequest = {},
                        onEmptyTrashRequest = {},
                    )
                }
            }
            composeRule.waitForIdle()

            val linkedRemoveRow = composeRule.onNodeWithTag("inventory_sheet_remove_folder")
            val _ = linkedRemoveRow.assertIsDisplayed()
            val _ = linkedRemoveRow.assertHeightIsAtLeast(48.dp)
            val _ = linkedRemoveRow.assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ContentDescription,
                    listOf("Remove from Current Outfit, ${linkedFolder.name}"),
                ),
            )
            val _ = linkedRemoveRow.performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            assertEquals(listOf(linkedFolderId), removedFolders)
        } finally {
            setConnectionState(host.session, ConnectionState.DISCONNECTED)
        }
    }
}
