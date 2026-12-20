package app.linkpoint.viewer.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class OutfitBusyStateSynchronizationRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000401")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000402")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000403")
    private val outfitAId = UUID.fromString("00000000-0000-4000-8000-000000000404")
    private val outfitBId = UUID.fromString("00000000-0000-4000-8000-000000000405")

    private fun sampleInventoryState(): InventoryState {
        val root = InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1)
        val cof = InventoryFolder(cofId, rootId, "Current Outfit", 46, 1)
        val myOutfits = InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1)
        val outfitA = InventoryFolder(outfitAId, myOutfitsId, "Cyber Streetwear", 47, 1)
        val outfitB = InventoryFolder(outfitBId, myOutfitsId, "Formal Evening", 47, 1)
        val jacketA = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000411"),
            parentId = outfitAId,
            name = "Neon Jacket",
            description = "",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            flags = WearableType.JACKET.code,
            assetId = UUID.randomUUID(),
        )
        val shirtB = InventoryItem(
            id = UUID.fromString("00000000-0000-4000-8000-000000000412"),
            parentId = outfitBId,
            name = "Silk Shirt",
            description = "",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            flags = WearableType.SHIRT.code,
            assetId = UUID.randomUUID(),
        )
        return InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to root,
                cofId to cof,
                myOutfitsId to myOutfits,
                outfitAId to outfitA,
                outfitBId to outfitB,
            ),
            items = mapOf(
                cofId to emptyList(),
                outfitAId to listOf(jacketA),
                outfitBId to listOf(shirtB),
            ),
            loaded = setOf(rootId, cofId, myOutfitsId, outfitAId, outfitBId),
        )
    }

    private fun setSessionInventory(session: ViewerSession, state: InventoryState) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as MutableStateFlow<InventoryState>
        flow.value = state
    }

    private fun setActiveOutfitOperation(session: ViewerSession, folderId: UUID?) {
        val field = ViewerSession::class.java.getDeclaredField("_activeOutfitOperationFolderId")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as MutableStateFlow<UUID?>
        flow.value = folderId
    }

    private fun setConnectionState(session: ViewerSession, state: ConnectionState) {
        val field = ViewerSession::class.java.getDeclaredField("_state")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as MutableStateFlow<ConnectionState>
        flow.value = state
    }

    @Test
    fun outfitLookbookSheetDisablesButtonsAndShowsBusyIndicatorWhileActive() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleInventoryState())
        setConnectionState(host.session, ConnectionState.CONNECTED)
        setActiveOutfitOperation(host.session, null)

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        OutfitLookbookSheet(
                            host = host,
                            onClose = {},
                            embeddedInSheet = true,
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("lookbook_outfit_wear_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_add_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_remove_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_wear_$outfitBId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_add_$outfitBId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_remove_$outfitBId").assertIsEnabled()
            composeRule.onNodeWithTag("lookbook_outfit_busy_$outfitAId", useUnmergedTree = true).assertDoesNotExist()

            composeRule.runOnUiThread {
                setActiveOutfitOperation(host.session, outfitAId)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("lookbook_outfit_wear_$outfitAId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_add_$outfitAId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_remove_$outfitAId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_wear_$outfitBId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_add_$outfitBId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_remove_$outfitBId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_busy_$outfitAId", useUnmergedTree = true).assertExists()
            composeRule.onNodeWithTag("lookbook_outfit_busy_$outfitBId", useUnmergedTree = true).assertDoesNotExist()

            composeRule.runOnUiThread {
                setActiveOutfitOperation(host.session, null)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("lookbook_outfit_wear_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_add_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_remove_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_wear_$outfitBId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_add_$outfitBId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_remove_$outfitBId").assertIsEnabled()
            composeRule.onNodeWithTag("lookbook_outfit_busy_$outfitAId", useUnmergedTree = true).assertDoesNotExist()
        } finally {
            setActiveOutfitOperation(host.session, null)
            setConnectionState(host.session, ConnectionState.DISCONNECTED)
        }
    }

    @Test
    fun inventoryFolderChipsDisableWhileSessionOutfitSwapIsBusy() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val inv = sampleInventoryState()
        setSessionInventory(host.session, inv)
        setConnectionState(host.session, ConnectionState.CONNECTED)
        setActiveOutfitOperation(host.session, null)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        InventoryScreen(host = host)
                    }
                }
            }
            composeRule.waitForIdle()

            // Navigate My Inventory -> My Outfits -> Cyber Streetwear
            val _ = composeRule.onNodeWithText("My Outfits").performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithText("Cyber Streetwear").performClick()
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_wear_current_folder").assertIsDisplayed().assertIsEnabled()
            val _ = composeRule.onNodeWithTag("inventory_add_current_folder").assertIsDisplayed().assertIsEnabled()
            val _ = composeRule.onNodeWithTag("inventory_remove_current_folder").assertIsDisplayed().assertIsEnabled()
            composeRule.onNodeWithTag("inventory_folder_outfit_busy", useUnmergedTree = true).assertDoesNotExist()

            composeRule.runOnUiThread {
                setActiveOutfitOperation(host.session, outfitAId)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_wear_current_folder").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_add_current_folder").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_remove_current_folder").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_folder_outfit_busy", useUnmergedTree = true).assertExists()

            composeRule.runOnUiThread {
                setActiveOutfitOperation(host.session, null)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_wear_current_folder").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("inventory_add_current_folder").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("inventory_remove_current_folder").assertIsEnabled()
            composeRule.onNodeWithTag("inventory_folder_outfit_busy", useUnmergedTree = true).assertDoesNotExist()
        } finally {
            setActiveOutfitOperation(host.session, null)
            setConnectionState(host.session, ConnectionState.DISCONNECTED)
        }
    }

    @Test
    fun inventoryActionSheetDisablesFolderOutfitActionsWhileSessionOutfitSwapIsBusy() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val inv = sampleInventoryState()
        val folderA = inv.folders[outfitAId]!!
        setSessionInventory(host.session, inv)
        setConnectionState(host.session, ConnectionState.CONNECTED)
        setActiveOutfitOperation(host.session, outfitBId)

        var wearClicks = 0
        var removeClicks = 0

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        InventoryActionBottomSheet(
                            target = InventoryTarget.Folder(folderA),
                            inv = inv,
                            host = host,
                            onDismiss = {},
                            onPrimaryLandmarkTeleport = {},
                            onPrimaryReadNotecard = {},
                            onPreviewTexture = {},
                            onEditNotecard = {},
                            onNewNotecard = {},
                            onWearFolderOutfit = { _, _ -> wearClicks++ },
                            onRemoveFolderOutfit = { _ -> removeClicks++ },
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
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_sheet_wear_folder").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_add_folder").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_sheet_remove_folder").assertIsNotEnabled()

            composeRule.runOnUiThread {
                setActiveOutfitOperation(host.session, null)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_sheet_wear_folder")
                .assertIsEnabled()
                .performSemanticsAction(SemanticsActions.OnClick)
            val _ = composeRule.onNodeWithTag("inventory_sheet_remove_folder")
                .assertIsEnabled()
                .performSemanticsAction(SemanticsActions.OnClick)
            composeRule.waitForIdle()
            assertEquals(1, wearClicks)
            assertEquals(1, removeClicks)
        } finally {
            setActiveOutfitOperation(host.session, null)
            setConnectionState(host.session, ConnectionState.DISCONNECTED)
        }
    }

    @Test
    fun outfitsAppearanceScreenReflectsSharedSessionBusyStateAcrossCards() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleInventoryState())
        setConnectionState(host.session, ConnectionState.CONNECTED)
        setActiveOutfitOperation(host.session, null)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "saved")

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        OutfitsAppearanceScreen(host = host)
                    }
                }
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNode(hasScrollToNodeAction())
                .performScrollToNode(hasTestTag("outfit_wear_$outfitAId"))
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("outfit_wear_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("outfit_wear_$outfitBId").assertIsEnabled()
            composeRule.onNodeWithTag("outfit_busy_loader_$outfitAId", useUnmergedTree = true).assertDoesNotExist()

            composeRule.runOnUiThread {
                setActiveOutfitOperation(host.session, outfitAId)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("outfit_wear_$outfitAId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("outfit_wear_$outfitBId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("outfit_busy_loader_$outfitAId", useUnmergedTree = true).assertExists()

            // In 2-column grid mode, Add and Remove live inside the card overflow menu and stay disabled while busy.
            val _ = composeRule.onNodeWithTag("outfit_more_$outfitAId").performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfit_add_$outfitAId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("outfit_remove_$outfitAId").assertIsNotEnabled()

            composeRule.runOnUiThread {
                setActiveOutfitOperation(host.session, null)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("outfit_wear_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("outfit_wear_$outfitBId").assertIsEnabled()
            composeRule.onNodeWithTag("outfit_busy_loader_$outfitAId", useUnmergedTree = true).assertDoesNotExist()
        } finally {
            setActiveOutfitOperation(host.session, null)
            setConnectionState(host.session, ConnectionState.DISCONNECTED)
        }
    }

    @Test
    fun outfitsAppearanceScreenListModeReflectsSharedSessionBusyStateAcrossCards() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleInventoryState())
        setConnectionState(host.session, ConnectionState.CONNECTED)
        setActiveOutfitOperation(host.session, null)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "saved")

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        OutfitsAppearanceScreen(host = host)
                    }
                }
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNode(hasScrollToNodeAction())
                .performScrollToNode(hasTestTag("outfits_view_mode_toggle"))
            val _ = composeRule.onNodeWithTag("outfits_view_mode_toggle").performClick()
            composeRule.waitForIdle()

            val _ = composeRule.onNode(hasScrollToNodeAction())
                .performScrollToNode(hasTestTag("outfit_wear_$outfitAId"))
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("outfit_card_$outfitAId").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("outfit_wear_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("outfit_add_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("outfit_remove_$outfitAId").assertIsEnabled()
            composeRule.onNodeWithTag("outfit_busy_loader_$outfitAId", useUnmergedTree = true).assertDoesNotExist()

            val _ = composeRule.onNode(hasScrollToNodeAction())
                .performScrollToNode(hasTestTag("outfit_wear_$outfitBId"))
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("outfit_card_$outfitBId").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("outfit_wear_$outfitBId").assertIsEnabled()
            composeRule.onNodeWithTag("outfit_busy_loader_$outfitBId", useUnmergedTree = true).assertDoesNotExist()

            composeRule.runOnUiThread {
                setActiveOutfitOperation(host.session, outfitAId)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("outfit_wear_$outfitBId").assertIsNotEnabled()
            composeRule.onNodeWithTag("outfit_busy_loader_$outfitBId", useUnmergedTree = true).assertDoesNotExist()

            val _ = composeRule.onNode(hasScrollToNodeAction())
                .performScrollToNode(hasTestTag("outfit_wear_$outfitAId"))
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("outfit_wear_$outfitAId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("outfit_add_$outfitAId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("outfit_remove_$outfitAId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("outfit_busy_loader_$outfitAId", useUnmergedTree = true).assertExists()

            composeRule.runOnUiThread {
                setActiveOutfitOperation(host.session, null)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("outfit_wear_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("outfit_add_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("outfit_remove_$outfitAId").assertIsEnabled()
            composeRule.onNodeWithTag("outfit_busy_loader_$outfitAId", useUnmergedTree = true).assertDoesNotExist()

            val _ = composeRule.onNode(hasScrollToNodeAction())
                .performScrollToNode(hasTestTag("outfit_wear_$outfitBId"))
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("outfit_wear_$outfitBId").assertIsEnabled()
        } finally {
            setActiveOutfitOperation(host.session, null)
            setConnectionState(host.session, ConnectionState.DISCONNECTED)
        }
    }
}
