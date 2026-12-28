package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
class WearableEditRoutingUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000201")
    private val clothingId = UUID.fromString("00000000-0000-4000-8000-000000000205")
    private val bodyPartsId = UUID.fromString("00000000-0000-4000-8000-000000000206")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000207")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000246")
    private val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000249")

    private val shapeItem = InventoryItem(
        id = UUID.fromString("70000000-0000-4000-8000-000000000001"),
        parentId = bodyPartsId,
        name = "Everyday Shape",
        assetType = InventoryActionLogic.ASSET_BODY_PART,
        invType = 18,
        description = "",
        flags = WearableType.SHAPE.code,
        assetId = UUID.fromString("80000000-0000-4000-8000-000000000001"),
    )
    private val tattooLayer1Item = InventoryItem(
        id = UUID.fromString("70000000-0000-4000-8000-000000000002"),
        parentId = clothingId,
        name = "Base Tattoo",
        assetType = InventoryActionLogic.ASSET_CLOTHING,
        invType = 18,
        description = "",
        flags = WearableType.TATTOO.code,
        assetId = UUID.fromString("80000000-0000-4000-8000-000000000002"),
    )
    private val tattooLayer2Item = InventoryItem(
        id = UUID.fromString("70000000-0000-4000-8000-000000000003"),
        parentId = clothingId,
        name = "Floral Tattoo",
        assetType = InventoryActionLogic.ASSET_CLOTHING,
        invType = 18,
        description = "",
        flags = WearableType.TATTOO.code,
        assetId = UUID.fromString("80000000-0000-4000-8000-000000000003"),
    )
    private val unwornJacketItem = InventoryItem(
        id = UUID.fromString("70000000-0000-4000-8000-000000000004"),
        parentId = clothingId,
        name = "Unworn Jacket",
        assetType = InventoryActionLogic.ASSET_CLOTHING,
        invType = 18,
        description = "",
        flags = WearableType.JACKET.code,
        assetId = UUID.fromString("80000000-0000-4000-8000-000000000004"),
    )
    private val attachmentItem = InventoryItem(
        id = UUID.fromString("70000000-0000-4000-8000-000000000005"),
        parentId = objectsId,
        name = "Cyber Visor",
        assetType = InventoryActionLogic.ASSET_OBJECT,
        invType = 6,
        description = "",
        assetId = UUID.fromString("80000000-0000-4000-8000-000000000005"),
    )

    private val tattooLayer2Link = InventoryItem(
        id = UUID.fromString("71000000-0000-4000-8000-000000000003"),
        parentId = outfitFolderId,
        name = tattooLayer2Item.name,
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 18,
        description = "",
        flags = WearableType.TATTOO.code,
        assetId = tattooLayer2Item.id,
    )
    private val unwornJacketLink = InventoryItem(
        id = UUID.fromString("71000000-0000-4000-8000-000000000004"),
        parentId = outfitFolderId,
        name = unwornJacketItem.name,
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 18,
        description = "",
        flags = WearableType.JACKET.code,
        assetId = unwornJacketItem.id,
    )
    private val attachmentLink = InventoryItem(
        id = UUID.fromString("71000000-0000-4000-8000-000000000005"),
        parentId = outfitFolderId,
        name = attachmentItem.name,
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 6,
        description = "",
        assetId = attachmentItem.id,
    )

    private fun sampleInventory(): InventoryState = InventoryState(
        rootId = rootId,
        folders = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
            InventoryFolder(bodyPartsId, rootId, "Body Parts", 13, 1),
            InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            InventoryFolder(outfitFolderId, rootId, "Streetwear", 47, 1),
        ).associateBy { it.id },
        items = mapOf(
            bodyPartsId to listOf(shapeItem),
            clothingId to listOf(tattooLayer1Item, tattooLayer2Item, unwornJacketItem),
            objectsId to listOf(attachmentItem),
            outfitFolderId to listOf(tattooLayer2Link, unwornJacketLink, attachmentLink),
        ),
        loaded = setOf(rootId, clothingId, bodyPartsId, objectsId, cofId, outfitFolderId),
    )

    @Suppress("UNCHECKED_CAST")
    private fun setSessionWornWearables(session: ViewerSession, wearables: Map<WearableType, List<WornWearable>>) {
        val storeField = ViewerSession::class.java.getDeclaredField("wornWearablesStore").apply { isAccessible = true }
        val store = storeField.get(session)
        val field = store.javaClass.getDeclaredField("_wornWearables").apply { isAccessible = true }
        (field.get(store) as MutableStateFlow<Map<WearableType, List<WornWearable>>>).value = wearables
    }

    @Test
    fun viewerHostRequestAndConsumeWearableEditUpdatesSubViewNavigationAndPendingState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "outfits")

        host.requestWearableEdit(WearableType.TATTOO, tattooLayer2Item.id)

        val pending = host.pendingWearableEdit.value
        assertNotNull(pending)
        assertEquals(WearableType.TATTOO, pending!!.wearableType)
        assertEquals(tattooLayer2Item.id, pending.itemId)
        assertEquals("appearance", host.subViews.activeSubView(ScreenSubViewRegistry.SCREEN_OUTFITS))
        assertEquals("OUTFITS", host.pendingTabNavigation.value?.second)

        // Non-matching requestId must not clear the pending request.
        host.consumeWearableEdit(pending.requestId + 1L)
        assertEquals(pending, host.pendingWearableEdit.value)

        // Matching requestId clears the pending request.
        host.consumeWearableEdit(pending.requestId)
        assertNull(host.pendingWearableEdit.value)
    }

    @Test
    fun currentlyWornEditButtonHas48dpTargetAndRoutesToRequestedSlotAndLayer() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        host.subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "outfits")
        setSessionWornWearables(
            host.session,
            mapOf(
                WearableType.SHAPE to listOf(
                    WornWearable(WearableType.SHAPE, shapeItem.id, shapeItem.assetId!!, shapeItem.name),
                ),
                WearableType.TATTOO to listOf(
                    WornWearable(WearableType.TATTOO, tattooLayer1Item.id, tattooLayer1Item.assetId!!, tattooLayer1Item.name),
                    WornWearable(WearableType.TATTOO, tattooLayer2Item.id, tattooLayer2Item.assetId!!, tattooLayer2Item.name),
                ),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                OutfitsAppearanceScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        val editTag = "worn_edit_tattoo_${tattooLayer2Item.id}"
        val _ = composeRule.onNodeWithTag(editTag)
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        // Switched to Appearance subview, consumed pending request, and focused Floral Tattoo.
        assertEquals("appearance", host.subViews.activeSubView(ScreenSubViewRegistry.SCREEN_OUTFITS))
        assertNull(host.pendingWearableEdit.value)
        val _ = composeRule.onAllNodesWithText("Floral Tattoo", substring = true).onFirst().assertIsDisplayed()
    }

    @Test
    fun appearanceEditorTabFallsBackToShapeAndConsumesWhenTargetWearableRemoved() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        setSessionWornWearables(
            host.session,
            mapOf(
                WearableType.SHAPE to listOf(
                    WornWearable(WearableType.SHAPE, shapeItem.id, shapeItem.assetId!!, shapeItem.name),
                ),
            ),
        )
        host.requestWearableEdit(WearableType.JACKET, unwornJacketItem.id)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                OutfitsAppearanceScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        assertNull(host.pendingWearableEdit.value)
        val _ = composeRule.onAllNodesWithText("Everyday Shape", substring = true).onFirst().assertIsDisplayed()
    }

    @Test
    fun inventoryActionBottomSheetShowsEditForWornWearableAndHidesForUnworn() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        val inv = sampleInventory()
        setSessionWornWearables(
            host.session,
            mapOf(
                WearableType.TATTOO to listOf(
                    WornWearable(WearableType.TATTOO, tattooLayer2Item.id, tattooLayer2Item.assetId!!, tattooLayer2Item.name),
                ),
            ),
        )

        var dismissed = false
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryActionBottomSheet(
                    target = InventoryTarget.Item(tattooLayer2Item),
                    inv = inv,
                    host = host,
                    onDismiss = { dismissed = true },
                    onPrimaryLandmarkTeleport = {},
                    onPrimaryReadNotecard = {},
                    onPreviewTexture = {},
                    onEditNotecard = {},
                    onNewNotecard = {},
                    onWearFolderOutfit = { _, _ -> },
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

        val _ = composeRule.onNodeWithTag("inventory_sheet_edit_wearable")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertTrue(dismissed)
        assertEquals(WearableType.TATTOO, host.pendingWearableEdit.value?.wearableType)
        assertEquals(tattooLayer2Item.id, host.pendingWearableEdit.value?.itemId)
    }

    @Test
    fun inventoryActionBottomSheetHidesEditForUnwornWearable() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        val inv = sampleInventory()
        setSessionWornWearables(host.session, emptyMap())

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryActionBottomSheet(
                    target = InventoryTarget.Item(unwornJacketItem),
                    inv = inv,
                    host = host,
                    onDismiss = {},
                    onPrimaryLandmarkTeleport = {},
                    onPrimaryReadNotecard = {},
                    onPreviewTexture = {},
                    onEditNotecard = {},
                    onNewNotecard = {},
                    onWearFolderOutfit = { _, _ -> },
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

        composeRule.onNodeWithTag("inventory_sheet_edit_wearable").assertDoesNotExist()
    }

    @Test
    fun savedOutfitContentsListShowsEditInOverflowOnlyForWornWearables() {
        val inv = sampleInventory()
        val wornTattoo = WornWearable(
            wearableType = WearableType.TATTOO,
            itemId = tattooLayer2Item.id,
            assetId = tattooLayer2Item.assetId!!,
            name = tattooLayer2Item.name,
        )
        val editedWearables = mutableListOf<WornWearable>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.width(320.dp)) {
                    SavedOutfitContentsList(
                        folderId = outfitFolderId,
                        inv = inv,
                        wornWearables = mapOf(WearableType.TATTOO to listOf(wornTattoo)),
                        wornAttachmentIds = setOf(attachmentItem.id),
                        isLoadingContents = false,
                        isConnected = true,
                        isOutfitSwapBusy = false,
                        onWearItem = { _, _ -> },
                        onTakeOffOrDetachItem = {},
                        onRemoveItemFromOutfit = {},
                        onEditWearableItem = { editedWearables += it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Worn wearable -> Edit appears in overflow menu and invokes callback with WornWearable.
        val _ = composeRule.onNodeWithTag("outfit_item_overflow_${tattooLayer2Link.id}").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("outfit_item_menu_edit_${tattooLayer2Link.id}")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(wornTattoo), editedWearables)

        // Unworn wearable -> Edit does not appear in overflow menu.
        val _ = composeRule.onNodeWithTag("outfit_item_overflow_${unwornJacketLink.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("outfit_item_menu_edit_${unwornJacketLink.id}").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("outfit_item_menu_add_${unwornJacketLink.id}").performClick()
        composeRule.waitForIdle()

        // Worn attachment -> Edit does not appear in overflow menu.
        val _ = composeRule.onNodeWithTag("outfit_item_overflow_${attachmentLink.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("outfit_item_menu_edit_${attachmentLink.id}").assertDoesNotExist()
    }
}
