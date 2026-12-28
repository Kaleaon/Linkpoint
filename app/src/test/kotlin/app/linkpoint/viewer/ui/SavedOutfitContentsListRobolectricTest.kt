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
import app.linkpoint.viewer.R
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
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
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
        val context = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val removedIds = mutableListOf<UUID>()
        val ok = executeOutfitItemRemoveFromOutfitAction(
            context = context,
            linkItem = jacketLink,
            isConnected = true,
            successMessage = "Removed Jacket from outfit",
            failureMessage = "Could not remove Jacket from outfit",
            removeItem = { id ->
                removedIds += id
                app.linkpoint.core.model.OutfitActionResult.Success(itemCount = 1)
            },
        )
        assertFalse(ok.isError)
        assertEquals("Removed Jacket from outfit", ok.text)
        assertEquals(listOf(jacketLink.id), removedIds)
        assertTrue("Must never delete target asset UUID", jacketTarget.id !in removedIds)

        val busyFailed = executeOutfitItemRemoveFromOutfitAction(
            context = context,
            linkItem = jacketLink,
            isConnected = true,
            successMessage = "Removed",
            failureMessage = "Could not remove Jacket from outfit",
            removeItem = {
                app.linkpoint.core.model.OutfitActionResult.Failed("Another outfit operation is in progress; please wait.")
            },
        )
        assertTrue(busyFailed.isError)
        assertEquals("Another outfit operation is in progress; please wait.", busyFailed.text)

        val sessionDisconnected = executeOutfitItemRemoveFromOutfitAction(
            context = context,
            linkItem = jacketLink,
            isConnected = true,
            successMessage = "Removed",
            failureMessage = "Failed",
            removeItem = { app.linkpoint.core.model.OutfitActionResult.NotConnected },
        )
        assertTrue(sessionDisconnected.isError)
        assertEquals(context.getString(R.string.outfits_action_not_connected), sessionDisconnected.text)

        val disconnected = executeOutfitItemRemoveFromOutfitAction(
            context = context,
            linkItem = jacketLink,
            isConnected = false,
            successMessage = "Removed",
            failureMessage = "Failed",
            removeItem = { throw AssertionError("Should not call removeItem when disconnected") },
        )
        assertTrue(disconnected.isError)
        assertEquals(context.getString(R.string.outfits_action_not_connected), disconnected.text)

        val failed = executeOutfitItemRemoveFromOutfitAction(
            context = context,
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
                context = context,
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
            context = context,
            linkItem = jacketTarget.copy(parentId = outfitFolderId),
            isConnected = true,
            successMessage = "Removed",
            failureMessage = "Could not remove original item from outfit",
            removeItem = { throw AssertionError("Must never call removeItem for a non-link original inventory item") },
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
        val context = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val wearOk = executeOutfitItemWearAction(context, "Leather Jacket", replace = false) {
            OutfitActionResult.Success(itemCount = 1)
        }
        assertFalse(wearOk.isError)
        assertEquals("Added Leather Jacket", wearOk.text)

        val wearReplaceOk = executeOutfitItemWearAction(context, "Leather Jacket", replace = true) {
            OutfitActionResult.Success(itemCount = 1)
        }
        assertFalse(wearReplaceOk.isError)
        assertEquals("Wearing Leather Jacket", wearReplaceOk.text)

        val takeOffMandatory = executeOutfitItemTakeOffOrDetachAction(context, "Base Shape", isAttachment = false) {
            OutfitActionResult.MandatoryBodyPart(WearableType.SHAPE)
        }
        assertTrue(takeOffMandatory.isError)
        assertEquals(
            context.getString(R.string.outfits_action_mandatory_body_part, WearableType.SHAPE.label),
            takeOffMandatory.text,
        )

        val takeOffGenericMandatory = executeOutfitItemTakeOffOrDetachAction(context, "Body", isAttachment = false) {
            OutfitActionResult.MandatoryBodyPart(null)
        }
        assertTrue(takeOffGenericMandatory.isError)
        assertEquals(
            context.getString(R.string.outfits_action_mandatory_body_part_generic),
            takeOffGenericMandatory.text,
        )

        val takeOffOk = executeOutfitItemTakeOffOrDetachAction(context, "Leather Jacket", isAttachment = false) {
            OutfitActionResult.Success(itemCount = 1)
        }
        assertFalse(takeOffOk.isError)
        assertEquals("Took off Leather Jacket", takeOffOk.text)

        val detachOk = executeOutfitItemTakeOffOrDetachAction(context, "Neon Shades", isAttachment = true) {
            OutfitActionResult.Success(itemCount = 1)
        }
        assertFalse(detachOk.isError)
        assertEquals("Detached Neon Shades", detachOk.text)

        val blankFailure = executeOutfitItemWearAction(context, "Leather Jacket", replace = true) {
            OutfitActionResult.Failed("")
        }
        assertTrue(blankFailure.isError)
        assertEquals(context.getString(R.string.outfits_action_failed), blankFailure.text)
    }

    @Test
    fun unloadedFolderShowsLoadingStateInsteadOfEmptyMessage() {
        val context = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val emptyMsg = context.getString(app.linkpoint.viewer.R.string.outfits_empty_contents)
        val unloadedInv = sampleInventory().copy(
            items = sampleInventory().items - outfitFolderId,
            loaded = sampleInventory().loaded - outfitFolderId,
        )

        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                app.linkpoint.viewer.ui.components.LocalReduceMotionPreference provides true,
            ) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    SavedOutfitContentsList(
                        folderId = outfitFolderId,
                        inv = unloadedInv,
                        wornWearables = emptyMap(),
                        wornAttachmentIds = emptySet(),
                        isLoadingContents = false,
                        isConnected = true,
                        isOutfitSwapBusy = false,
                        onWearItem = { _, _ -> },
                        onTakeOffOrDetachItem = {},
                        onRemoveItemFromOutfit = {},
                        testTagPrefix = "unloaded",
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("unloaded_contents_loading_$outfitFolderId").assertIsDisplayed()
        composeRule.onNode(androidx.compose.ui.test.hasText(emptyMsg)).assertDoesNotExist()
    }

    @Test
    fun loadedEmptyFolderShowsEmptyMessageAndHidesLoadingState() {
        val context = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val emptyMsg = context.getString(app.linkpoint.viewer.R.string.outfits_empty_contents)
        val loadedEmptyInv = sampleInventory().copy(
            items = sampleInventory().items + (outfitFolderId to emptyList()),
            loaded = sampleInventory().loaded + outfitFolderId,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SavedOutfitContentsList(
                    folderId = outfitFolderId,
                    inv = loadedEmptyInv,
                    wornWearables = emptyMap(),
                    wornAttachmentIds = emptySet(),
                    isLoadingContents = false,
                    isConnected = true,
                    isOutfitSwapBusy = false,
                    onWearItem = { _, _ -> },
                    onTakeOffOrDetachItem = {},
                    onRemoveItemFromOutfit = {},
                    testTagPrefix = "loaded_empty",
                )
            }
        }

        composeRule.onNodeWithTag("loaded_empty_contents_loading_$outfitFolderId").assertDoesNotExist()
        val _ = composeRule.onNode(androidx.compose.ui.test.hasText(emptyMsg)).assertIsDisplayed()
    }

    @Test
    fun trashedTargetLinksShowInTrashBadgeDisableWearAndKeepFindOriginalRemoveAndWornDetachActive() {
        val context = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val inTrashLabel = context.getString(R.string.outfits_item_badge_in_trash)
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000105")
        val trashedJacket = jacketTarget.copy(parentId = trashId)
        val trashedShades = shadesTarget.copy(parentId = trashId)

        val base = sampleInventory()
        val inv = base.copy(
            folders = base.folders + (trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1)),
            items = base.items + mapOf(
                clothingId to emptyList(),
                objectsId to emptyList(),
                trashId to listOf(trashedJacket, trashedShades),
            ),
            loaded = base.loaded + trashId,
        )

        val wearCalls = mutableListOf<Pair<UUID, Boolean>>()
        val takeOffCalls = mutableListOf<UUID>()
        val removeCalls = mutableListOf<UUID>()
        val findOriginalCalls = mutableListOf<UUID>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(modifier = Modifier.width(150.dp)) {
                    SavedOutfitContentsList(
                        folderId = outfitFolderId,
                        inv = inv,
                        wornWearables = emptyMap(),
                        wornAttachmentIds = setOf(trashedShades.id),
                        isLoadingContents = false,
                        isConnected = true,
                        isOutfitSwapBusy = false,
                        onWearItem = { item, replace -> wearCalls += item.id to replace },
                        onTakeOffOrDetachItem = { item -> takeOffCalls += item.id },
                        onRemoveItemFromOutfit = { item -> removeCalls += item.id },
                        onFindOriginalItem = { item -> findOriginalCalls += item.id },
                        testTagPrefix = "trashed_outfit",
                    )
                }
            }
        }

        // Unworn jacket link targeting Trash: shows In Trash badge, no primary ADD/WEAR chip.
        val _ = composeRule.onNodeWithTag("trashed_outfit_item_trash_badge_${jacketLink.id}")
            .assertIsDisplayed()
        composeRule.onNodeWithTag("trashed_outfit_item_primary_${jacketLink.id}").assertDoesNotExist()
        val _ = composeRule.onNode(
            androidx.compose.ui.test.hasContentDescription(
                app.linkpoint.viewer.ui.components.AccessibleControlsDefaults.formatEntityActionLabel(
                    inTrashLabel,
                    trashedJacket.name,
                ),
            ),
        ).assertIsDisplayed()

        // Find Original stays active.
        val _ = composeRule.onNodeWithTag("trashed_outfit_item_find_original_${jacketLink.id}")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(listOf(jacketLink.id), findOriginalCalls)

        // Overflow menu hides Add and Wear (Replace) but keeps Remove from outfit active.
        val _ = composeRule.onNodeWithTag("trashed_outfit_item_overflow_${jacketLink.id}")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        composeRule.onNodeWithTag("trashed_outfit_item_menu_add_${jacketLink.id}").assertDoesNotExist()
        composeRule.onNodeWithTag("trashed_outfit_item_menu_wear_${jacketLink.id}").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("trashed_outfit_item_menu_remove_${jacketLink.id}")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(listOf(jacketLink.id), removeCalls)

        // Worn attachment link targeting Trash: shows both Worn and In Trash badges, and keeps Detach active.
        val _ = composeRule.onNodeWithTag("trashed_outfit_item_worn_badge_${shadesLink.id}").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("trashed_outfit_item_trash_badge_${shadesLink.id}").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("trashed_outfit_item_primary_${shadesLink.id}")
            .assertIsDisplayed()
            .assertIsEnabled()
            .performClick()
        assertEquals(listOf(shadesLink.id), takeOffCalls)
        assertTrue(wearCalls.isEmpty())

        // Non-trashed shape link does not show an In Trash badge.
        composeRule.onNodeWithTag("trashed_outfit_item_trash_badge_${shapeLink.id}").assertDoesNotExist()
    }
}
