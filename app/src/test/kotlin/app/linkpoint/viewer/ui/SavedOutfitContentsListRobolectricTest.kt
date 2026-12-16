package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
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
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class SavedOutfitContentsListRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
    private val clothingId = UUID.fromString("00000000-0000-4000-8000-000000000101")
    private val bodyPartsId = UUID.fromString("00000000-0000-4000-8000-000000000102")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000103")
    private val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000104")

    private val jacketTarget = InventoryItem(
        id = UUID.fromString("50000000-0000-4000-8000-000000000001"),
        parentId = clothingId,
        name = "Very Long Cybernetic Neon Trench Coat Deluxe Edition",
        assetType = InventoryActionLogic.ASSET_CLOTHING,
        invType = 18,
        description = "",
        flags = WearableType.JACKET.code,
        assetId = UUID.fromString("60000000-0000-4000-8000-000000000001"),
    )
    private val jacketLink = InventoryItem(
        id = UUID.fromString("51000000-0000-4000-8000-000000000001"),
        parentId = outfitFolderId,
        name = "Jacket Link",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 18,
        description = "",
        flags = WearableType.JACKET.code,
        assetId = jacketTarget.id,
    )

    private val shapeTarget = InventoryItem(
        id = UUID.fromString("50000000-0000-4000-8000-000000000002"),
        parentId = bodyPartsId,
        name = "Base Shape",
        assetType = InventoryActionLogic.ASSET_BODY_PART,
        invType = 18,
        description = "",
        flags = WearableType.SHAPE.code,
        assetId = UUID.fromString("60000000-0000-4000-8000-000000000002"),
    )
    private val shapeLink = InventoryItem(
        id = UUID.fromString("51000000-0000-4000-8000-000000000002"),
        parentId = outfitFolderId,
        name = "Base Shape",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 18,
        description = "",
        flags = WearableType.SHAPE.code,
        assetId = shapeTarget.id,
    )

    private val shadesTarget = InventoryItem(
        id = UUID.fromString("50000000-0000-4000-8000-000000000003"),
        parentId = objectsId,
        name = "Neon Shades",
        assetType = InventoryActionLogic.ASSET_OBJECT,
        invType = 6,
        description = "",
        assetId = UUID.fromString("60000000-0000-4000-8000-000000000003"),
    )
    private val shadesLink = InventoryItem(
        id = UUID.fromString("51000000-0000-4000-8000-000000000003"),
        parentId = outfitFolderId,
        name = "Neon Shades",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 6,
        description = "",
        assetId = shadesTarget.id,
    )

    private fun sampleInventory(): InventoryState = InventoryState(
        rootId = rootId,
        folders = listOf(
            InventoryFolder(rootId, null, "My Inventory", 8, 1),
            InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
            InventoryFolder(bodyPartsId, rootId, "Body Parts", 13, 1),
            InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            InventoryFolder(outfitFolderId, rootId, "Night Out", -1, 1),
        ).associateBy { it.id },
        items = mapOf(
            clothingId to listOf(jacketTarget),
            bodyPartsId to listOf(shapeTarget),
            objectsId to listOf(shadesTarget),
            outfitFolderId to listOf(jacketLink, shapeLink, shadesLink),
        ),
        loaded = setOf(rootId, clothingId, bodyPartsId, objectsId, outfitFolderId),
    )

    @Test
    fun narrowCardRendersInteractiveControlsWith48dpTargetsAndInvokesCallbacks() {
        val inv = sampleInventory()
        val wornWearables = mapOf(
            WearableType.SHAPE to listOf(
                WornWearable(
                    wearableType = WearableType.SHAPE,
                    itemId = shapeTarget.id,
                    assetId = shapeTarget.assetId!!,
                    name = shapeTarget.name,
                ),
            ),
        )
        val wornAttachmentIds = setOf(shadesTarget.id)

        val wearCalls = mutableListOf<Pair<UUID, Boolean>>()
        val takeOffCalls = mutableListOf<UUID>()
        val removeCalls = mutableListOf<UUID>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                // Simulate a narrow 2-column grid card inner width.
                Box(modifier = Modifier.width(150.dp)) {
                    SavedOutfitContentsList(
                        folderId = outfitFolderId,
                        inv = inv,
                        wornWearables = wornWearables,
                        wornAttachmentIds = wornAttachmentIds,
                        isLoadingContents = false,
                        isConnected = true,
                        isOutfitSwapBusy = false,
                        onWearItem = { item, replace -> wearCalls += item.id to replace },
                        onTakeOffOrDetachItem = { item -> takeOffCalls += item.id },
                        onRemoveItemFromOutfit = { item -> removeCalls += item.id },
                        testTagPrefix = "outfit",
                    )
                }
            }
        }

        // Unworn jacket: primary Add enabled, >= 48dp touch target, overflow >= 48dp.
        val _ = composeRule.onNodeWithTag("outfit_item_primary_${jacketLink.id}")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(listOf(jacketLink.id to false), wearCalls)

        val _ = composeRule.onNodeWithTag("outfit_item_overflow_${jacketLink.id}")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        // Overflow menu offers Wear (Replace) and Remove from outfit.
        val _ = composeRule.onNodeWithTag("outfit_item_menu_wear_${jacketLink.id}")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(listOf(jacketLink.id to false, jacketLink.id to true), wearCalls)

        // Re-open overflow to test Remove from outfit passes the link's own ID (not target ID).
        val _ = composeRule.onNodeWithTag("outfit_item_overflow_${jacketLink.id}").performClick()
        val _ = composeRule.onNodeWithTag("outfit_item_menu_remove_${jacketLink.id}")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(listOf(jacketLink.id), removeCalls)

        // Worn mandatory body part (Shape): shows Worn badge, Take Off primary button is disabled.
        val _ = composeRule.onNodeWithTag("outfit_item_worn_badge_${shapeLink.id}").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("outfit_item_primary_${shapeLink.id}")
            .assertIsDisplayed()
            .assertIsNotEnabled()
            .assertHeightIsAtLeast(48.dp)

        // Worn attachment (Shades): shows Worn badge, Detach primary button is enabled and invokes callback.
        val _ = composeRule.onNodeWithTag("outfit_item_worn_badge_${shadesLink.id}").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("outfit_item_primary_${shadesLink.id}")
            .assertIsDisplayed()
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(listOf(shadesLink.id), takeOffCalls)
    }

    @Test
    fun busyAndDisconnectedStatesDisablePerItemMutationControls() {
        val inv = sampleInventory()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SavedOutfitContentsList(
                    folderId = outfitFolderId,
                    inv = inv,
                    wornWearables = emptyMap(),
                    wornAttachmentIds = emptySet(),
                    isLoadingContents = false,
                    isConnected = false,
                    isOutfitSwapBusy = false,
                    onWearItem = { _, _ -> },
                    onTakeOffOrDetachItem = {},
                    onRemoveItemFromOutfit = {},
                    testTagPrefix = "disconnected",
                )
            }
        }

        val _ = composeRule.onNodeWithTag("disconnected_item_primary_${jacketLink.id}").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("disconnected_item_overflow_${jacketLink.id}").assertIsNotEnabled()
    }

    @Test
    fun busyOutfitSwapDisablesPerItemMutationControls() {
        val inv = sampleInventory()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SavedOutfitContentsList(
                    folderId = outfitFolderId,
                    inv = inv,
                    wornWearables = emptyMap(),
                    wornAttachmentIds = emptySet(),
                    isLoadingContents = false,
                    isConnected = true,
                    isOutfitSwapBusy = true,
                    onWearItem = { _, _ -> },
                    onTakeOffOrDetachItem = {},
                    onRemoveItemFromOutfit = {},
                    testTagPrefix = "busy",
                )
            }
        }

        val _ = composeRule.onNodeWithTag("busy_item_primary_${jacketLink.id}").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("busy_item_overflow_${jacketLink.id}").assertIsNotEnabled()
    }

    @Test
    fun savedOutfitLookbookCardExpandedRendersInteractiveItemRows() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val inv = sampleInventory()
        val folder = inv.folders.getValue(outfitFolderId)
        val wornCalls = mutableListOf<Pair<UUID, Boolean>>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SavedOutfitLookbookCard(
                    host = app.host,
                    inv = inv,
                    folder = folder,
                    isActiveOutfit = false,
                    isPinned = false,
                    isExpanded = true,
                    isLoadingContents = false,
                    thumbnailRevision = 0L,
                    onToggleExpand = {},
                    onTogglePin = {},
                    onRefreshThumbnail = {},
                    onWear = {},
                    onAdd = {},
                    onRemove = {},
                    onRename = {},
                    onDelete = {},
                    isConnected = true,
                    onWearItem = { item, replace -> wornCalls += item.id to replace },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("outfit_contents_$outfitFolderId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("outfit_item_primary_${jacketLink.id}")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(listOf(jacketLink.id to false), wornCalls)
    }

    @Test
    fun removeFromOutfitActionDeletesOnlyLinkIdAndFormatsOutcomes() = runBlocking {
        val removedIds = mutableListOf<UUID>()
        val ok = executeOutfitItemRemoveFromOutfitAction(
            linkItem = jacketLink,
            isConnected = true,
            successMessage = "Removed Jacket from outfit",
            failureMessage = "Could not remove Jacket from outfit",
            removeItem = { id -> removedIds += id },
        )
        assertFalse(ok.isError)
        assertEquals("Removed Jacket from outfit", ok.text)
        assertEquals(listOf(jacketLink.id), removedIds)
        assertTrue("Must never delete target asset UUID", jacketTarget.id !in removedIds)

        val disconnected = executeOutfitItemRemoveFromOutfitAction(
            linkItem = jacketLink,
            isConnected = false,
            successMessage = "Removed",
            failureMessage = "Failed",
            removeItem = { fail("Should not call removeItem when disconnected") },
        )
        assertTrue(disconnected.isError)
        assertTrue(disconnected.text.contains("Not connected", ignoreCase = true))

        val failed = executeOutfitItemRemoveFromOutfitAction(
            linkItem = jacketLink,
            isConnected = true,
            successMessage = "Removed",
            failureMessage = "Could not remove Jacket from outfit",
            removeItem = { throw IllegalStateException("Server rejected delete") },
        )
        assertTrue(failed.isError)
        assertEquals("Server rejected delete", failed.text)

        try {
            val _ = executeOutfitItemRemoveFromOutfitAction(
                linkItem = jacketLink,
                isConnected = true,
                successMessage = "Removed",
                failureMessage = "Failed",
                removeItem = { throw CancellationException("cancelled") },
            )
            fail("Expected CancellationException to be rethrown")
        } catch (_: CancellationException) {
            // Expected
        }

        // Non-link original inventory item must be rejected without invoking removeItem.
        val nonLinkRejected = executeOutfitItemRemoveFromOutfitAction(
            linkItem = jacketTarget.copy(parentId = outfitFolderId),
            isConnected = true,
            successMessage = "Removed",
            failureMessage = "Could not remove original item from outfit",
            removeItem = { fail("Must never call removeItem for a non-link original inventory item") },
        )
        assertTrue(nonLinkRejected.isError)
        assertEquals("Could not remove original item from outfit", nonLinkRejected.text)
    }

    @Test
    fun nonLinkOriginalItemsOmitRemoveMenuAndHideEmptyOverflowButton() {
        val originalWearable = jacketTarget.copy(
            id = UUID.fromString("52000000-0000-4000-8000-000000000001"),
            parentId = outfitFolderId,
        )
        val originalNotecard = InventoryItem(
            id = UUID.fromString("52000000-0000-4000-8000-000000000002"),
            parentId = outfitFolderId,
            name = "Outfit Care Instructions",
            assetType = InventoryActionLogic.ASSET_NOTECARD,
            invType = 7,
            description = "",
            assetId = UUID.fromString("62000000-0000-4000-8000-000000000002"),
        )
        val inv = sampleInventory().copy(
            items = sampleInventory().items + (outfitFolderId to listOf(originalWearable, originalNotecard)),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SavedOutfitContentsList(
                    folderId = outfitFolderId,
                    inv = inv,
                    wornWearables = emptyMap(),
                    wornAttachmentIds = emptySet(),
                    isLoadingContents = false,
                    isConnected = true,
                    isOutfitSwapBusy = false,
                    onWearItem = { _, _ -> },
                    onTakeOffOrDetachItem = {},
                    onRemoveItemFromOutfit = {},
                    testTagPrefix = "nonlink",
                )
            }
        }

        // Non-link wearable still shows primary Add and overflow menu (Add / Wear (Replace)),
        // but omits the destructive "Remove from outfit" menu item.
        val _ = composeRule.onNodeWithTag("nonlink_item_primary_${originalWearable.id}")
            .assertIsDisplayed()
            .assertIsEnabled()
        val _ = composeRule.onNodeWithTag("nonlink_item_overflow_${originalWearable.id}")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        val _ = composeRule.onNodeWithTag("nonlink_item_menu_wear_${originalWearable.id}")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("nonlink_item_menu_remove_${originalWearable.id}")
            .assertDoesNotExist()

        // Non-link, non-wearable item has zero overflow actions so neither primary nor overflow button is shown.
        val _ = composeRule.onNodeWithTag("nonlink_item_row_${originalNotecard.id}")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("nonlink_item_primary_${originalNotecard.id}")
            .assertDoesNotExist()
        composeRule.onNodeWithTag("nonlink_item_overflow_${originalNotecard.id}")
            .assertDoesNotExist()
    }

    @Test
    fun wearAndTakeOffHelpersFormatResultsThroughFormatOutfitActionResult() {
        val wearOk = executeOutfitItemWearAction("Leather Jacket", replace = false) {
            OutfitActionResult.Success(itemCount = 1)
        }
        assertFalse(wearOk.isError)
        assertEquals("Added Leather Jacket", wearOk.text)

        val wearReplaceOk = executeOutfitItemWearAction("Leather Jacket", replace = true) {
            OutfitActionResult.Success(itemCount = 1)
        }
        assertFalse(wearReplaceOk.isError)
        assertEquals("Wearing Leather Jacket", wearReplaceOk.text)

        val takeOffMandatory = executeOutfitItemTakeOffOrDetachAction("Base Shape", isAttachment = false) {
            OutfitActionResult.MandatoryBodyPart(WearableType.SHAPE)
        }
        assertTrue(takeOffMandatory.isError)
        assertTrue(takeOffMandatory.text.contains("Shape"))

        val detachOk = executeOutfitItemTakeOffOrDetachAction("Neon Shades", isAttachment = true) {
            OutfitActionResult.Success(itemCount = 1)
        }
        assertFalse(detachOk.isError)
        assertEquals("Detached Neon Shades", detachOk.text)
    }
}
