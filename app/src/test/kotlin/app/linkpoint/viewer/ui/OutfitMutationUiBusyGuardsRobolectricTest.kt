package app.linkpoint.viewer.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class OutfitMutationUiBusyGuardsRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000701")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000702")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000703")
    private val outfitAId = UUID.fromString("00000000-0000-4000-8000-000000000704")
    private val clothingFolderId = UUID.fromString("00000000-0000-4000-8000-000000000705")

    private val shirt1Id = UUID.fromString("00000000-0000-4000-8000-000000000711")
    private val shirt2Id = UUID.fromString("00000000-0000-4000-8000-000000000712")
    private val jacketId = UUID.fromString("00000000-0000-4000-8000-000000000713")
    private val hatItemId = UUID.fromString("00000000-0000-4000-8000-000000000714")
    private val hatCofLinkId = UUID.fromString("00000000-0000-4000-8000-000000000715")
    private val baseOutfitLinkId = UUID.fromString("00000000-0000-4000-8000-000000000716")

    private fun sampleInventory(): InventoryState {
        val root = InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1)
        val cof = InventoryFolder(cofId, rootId, "Current Outfit", 46, 1)
        val myOutfits = InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1)
        val outfitA = InventoryFolder(outfitAId, myOutfitsId, "Cyber Look", 47, 1)
        val clothing = InventoryFolder(clothingFolderId, rootId, "Clothing", 5, 1)

        val shirt1 = InventoryItem(
            id = shirt1Id,
            parentId = clothingFolderId,
            name = "Base Shirt",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.SHIRT.code,
            assetId = UUID.randomUUID(),
        )
        val shirt2 = InventoryItem(
            id = shirt2Id,
            parentId = clothingFolderId,
            name = "Top Shirt",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.SHIRT.code,
            assetId = UUID.randomUUID(),
        )
        val jacket = InventoryItem(
            id = jacketId,
            parentId = clothingFolderId,
            name = "Street Jacket",
            description = "",
            assetType = 5,
            invType = 18,
            flags = WearableType.JACKET.code,
            assetId = UUID.randomUUID(),
        )
        val hatItem = InventoryItem(
            id = hatItemId,
            parentId = clothingFolderId,
            name = "Cyber Hat",
            description = "",
            assetType = 6,
            invType = 6,
            flags = 0,
            assetId = UUID.randomUUID(),
        )
        val hatCofLink = InventoryItem(
            id = hatCofLinkId,
            parentId = cofId,
            name = "Cyber Hat",
            description = "",
            assetType = 24,
            invType = 6,
            flags = 0,
            assetId = hatItemId,
        )
        val baseOutfitLink = InventoryItem(
            id = baseOutfitLinkId,
            parentId = cofId,
            name = "Cyber Look",
            description = "",
            assetType = 25,
            invType = 8,
            flags = 0,
            assetId = outfitAId,
        )

        return InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to root,
                cofId to cof,
                myOutfitsId to myOutfits,
                outfitAId to outfitA,
                clothingFolderId to clothing,
            ),
            items = mapOf(
                rootId to listOf(shirt1, jacket),
                cofId to listOf(baseOutfitLink, hatCofLink),
                outfitAId to listOf(shirt1),
                clothingFolderId to listOf(shirt1, shirt2, jacket, hatItem),
            ),
            loaded = setOf(rootId, cofId, myOutfitsId, outfitAId, clothingFolderId),
        )
    }

    private fun setSessionField(session: ViewerSession, fieldName: String, value: Any?) {
        if (fieldName == "_wornWearables") {
            val storeField = ViewerSession::class.java.getDeclaredField("wornWearablesStore")
            storeField.isAccessible = true
            val store = storeField.get(session)
            val field = store.javaClass.getDeclaredField("_wornWearables")
            field.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val flow = field.get(store) as MutableStateFlow<Any?>
            flow.value = value
            return
        }
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = field.get(session) as MutableStateFlow<Any?>
        flow.value = value
    }

    private fun setWornAttachmentIds(session: ViewerSession, ids: Set<UUID>) {
        val reconcilerField = ViewerSession::class.java.getDeclaredField("attachmentStateReconciler")
        reconcilerField.isAccessible = true
        val reconciler = reconcilerField.get(session)
        val idsField = reconciler.javaClass.getDeclaredField("_wornAttachmentIds")
        idsField.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val flow = idsField.get(reconciler) as MutableStateFlow<Set<UUID>>
        flow.value = ids
    }

    private fun resetSession(session: ViewerSession) {
        setSessionField(session, "_state", ConnectionState.DISCONNECTED)
        setSessionField(session, "_isOutfitMutationBusy", false)
        setSessionField(session, "_activeOutfitOperationFolderId", null)
        setSessionField(session, "_wornWearables", emptyMap<WearableType, List<WornWearable>>())
        setWornAttachmentIds(session, emptySet())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun outfitsAppearanceScreenGatesSaveStripTakeOffRenameAndDeleteOnBusyState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionField(host.session, "_inventory", sampleInventory())
        setSessionField(host.session, "_state", ConnectionState.CONNECTED)
        setSessionField(host.session, "_isOutfitMutationBusy", false)
        setSessionField(host.session, "_activeOutfitOperationFolderId", null)
        setSessionField(
            host.session,
            "_wornWearables",
            mapOf(
                WearableType.SHIRT to listOf(
                    WornWearable(WearableType.SHIRT, shirt1Id, UUID.randomUUID(), "Base Shirt"),
                ),
            ),
        )
        setWornAttachmentIds(host.session, setOf(hatItemId))
        host.subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "outfits")

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        OutfitsAppearanceScreen(host = host)
                    }
                }
            }
            composeRule.waitForIdle()

            // Header save controls enabled when connected & idle.
            val _ = composeRule.onNodeWithTag("outfits_save_in_place_button").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("outfits_save_as_button").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("outfits_detach_all_button").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("outfits_reset_skeleton_button").assertIsEnabled()

            // Strip & take-off controls on WORN sub-view enabled when connected & idle.
            val _ = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("outfits_remove_all_clothes_button"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfits_remove_all_clothes_button").assertIsEnabled()

            val _ = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("worn_takeoff_shirt_$shirt1Id"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("worn_takeoff_shirt_$shirt1Id").assertIsEnabled()

            val _ = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("cof_detach_$hatCofLinkId"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("cof_detach_$hatCofLinkId").assertIsEnabled()

            // Switch to SAVED sub-view: card rename & delete live in the overflow menu; enabled when connected & idle.
            composeRule.runOnUiThread {
                host.subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "saved")
            }
            composeRule.waitForIdle()
            val _ = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("outfit_more_$outfitAId"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfit_more_$outfitAId").performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfit_rename_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("outfit_delete_$outfitAId").assertIsEnabled()
            // Espresso is not on the unit-test classpath; dismiss the overflow
            // menu with Escape on its always-enabled refresh-thumbnail item.
            val refreshThumbItem = composeRule.onNodeWithTag("outfit_refresh_thumb_$outfitAId")
            val _ = refreshThumbItem.requestFocus()
            composeRule.waitForIdle()
            val _ = refreshThumbItem.performKeyInput { pressKey(Key.Escape) }
            composeRule.waitForIdle()

            // Toggle isOutfitMutationBusy = true (without setting activeOutfitOperationFolderId).
            composeRule.runOnUiThread {
                setSessionField(host.session, "_isOutfitMutationBusy", true)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("outfit_more_$outfitAId"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfit_more_$outfitAId").performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfit_rename_$outfitAId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("outfit_delete_$outfitAId").assertIsNotEnabled()
            val refreshThumbItemBusy = composeRule.onNodeWithTag("outfit_refresh_thumb_$outfitAId")
            val _ = refreshThumbItemBusy.requestFocus()
            composeRule.waitForIdle()
            val _ = refreshThumbItemBusy.performKeyInput { pressKey(Key.Escape) }
            composeRule.waitForIdle()
            val _ = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("outfits_save_in_place_button"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfits_save_in_place_button").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("outfits_save_as_button").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("outfits_detach_all_button").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("outfits_reset_skeleton_button").assertIsNotEnabled()

            // Switch back to WORN sub-view while busy and verify worn controls stay disabled.
            composeRule.runOnUiThread {
                host.subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "outfits")
            }
            composeRule.waitForIdle()
            val _ = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("outfits_remove_all_clothes_button"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfits_remove_all_clothes_button").assertIsNotEnabled()
            val _ = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("worn_takeoff_shirt_$shirt1Id"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("worn_takeoff_shirt_$shirt1Id").assertIsNotEnabled()
            val _ = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("cof_detach_$hatCofLinkId"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("cof_detach_$hatCofLinkId").assertIsNotEnabled()
        } finally {
            resetSession(host.session)
        }
    }

    @Test
    fun outfitLookbookSheetGatesSaveAsOnBusyState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionField(host.session, "_inventory", sampleInventory())
        setSessionField(host.session, "_state", ConnectionState.CONNECTED)
        setSessionField(host.session, "_isOutfitMutationBusy", false)
        setSessionField(host.session, "_activeOutfitOperationFolderId", null)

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

            val _ = composeRule.onNodeWithTag("outfit_lookbook_save_as").assertIsEnabled()

            composeRule.runOnUiThread {
                setSessionField(host.session, "_isOutfitMutationBusy", true)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("outfit_lookbook_save_as").assertIsNotEnabled()

            composeRule.runOnUiThread {
                setSessionField(host.session, "_isOutfitMutationBusy", false)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("outfit_lookbook_save_as").assertIsEnabled()
        } finally {
            resetSession(host.session)
        }
    }

    @Test
    fun inventoryBulkActionBarGatesWearAndDetachOnBusyState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionField(host.session, "_inventory", sampleInventory())
        setSessionField(host.session, "_state", ConnectionState.CONNECTED)
        setSessionField(host.session, "_isOutfitMutationBusy", false)
        setSessionField(host.session, "_activeOutfitOperationFolderId", null)
        setSessionField(
            host.session,
            "_wornWearables",
            mapOf(
                WearableType.SHIRT to listOf(
                    WornWearable(WearableType.SHIRT, shirt1Id, UUID.randomUUID(), "Base Shirt"),
                ),
            ),
        )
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

            // Navigate into Clothing folder and long-press Base Shirt to enter multi-select mode.
            val _ = composeRule.onNodeWithText("Clothing").performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithText("Base Shirt").performTouchInput { longClick() }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_bulk_wear_add").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("inventory_bulk_detach").assertIsEnabled()

            composeRule.runOnUiThread {
                setSessionField(host.session, "_isOutfitMutationBusy", true)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_bulk_wear_add").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_bulk_detach").assertIsNotEnabled()

            composeRule.runOnUiThread {
                setSessionField(host.session, "_isOutfitMutationBusy", false)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_bulk_wear_add").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("inventory_bulk_detach").assertIsEnabled()
        } finally {
            resetSession(host.session)
        }
    }

    @Test
    fun bomWearablesStatusCardShowsRebakeWithoutWearableChips() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionField(host.session, "_inventory", sampleInventory())
        setSessionField(host.session, "_state", ConnectionState.CONNECTED)
        setSessionField(host.session, "_isOutfitMutationBusy", false)
        setSessionField(host.session, "_activeOutfitOperationFolderId", null)
        setSessionField(
            host.session,
            "_wornWearables",
            mapOf(
                WearableType.SHIRT to listOf(
                    WornWearable(WearableType.SHIRT, shirt1Id, UUID.randomUUID(), "Base Shirt"),
                ),
            ),
        )

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        BomWearablesStatusCard(
                            host = host,
                            wornItems = emptyList(),
                            onRebake = {},
                        )
                    }
                }
            }
            composeRule.waitForIdle()

            // The card is a BoM summary + rebake control now; wearable
            // take-off gating lives in the BoM layer manager tab test below.
            composeRule.onNodeWithTag("bom_wearable_chip_shirt").assertDoesNotExist()
            val _ = composeRule.onNodeWithTag("outfits_rebake_button").assertIsEnabled()

            composeRule.runOnUiThread {
                setSessionField(host.session, "_isOutfitMutationBusy", true)
            }
            composeRule.waitForIdle()

            // Outfit-mutation busy does not gate rebake (appearance sync does).
            val _ = composeRule.onNodeWithTag("outfits_rebake_button").assertIsEnabled()

            composeRule.runOnUiThread {
                setSessionField(host.session, "_isOutfitMutationBusy", false)
                setSessionField(host.session, "_state", ConnectionState.DISCONNECTED)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("outfits_rebake_button").assertIsEnabled()
        } finally {
            resetSession(host.session)
        }
    }

    @Test
    fun bomLayerManagerTabGatesControlsOnConnectionAndBusyState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionField(host.session, "_inventory", sampleInventory())
        setSessionField(host.session, "_state", ConnectionState.DISCONNECTED)
        setSessionField(host.session, "_isOutfitMutationBusy", false)
        setSessionField(host.session, "_activeOutfitOperationFolderId", null)
        setSessionField(
            host.session,
            "_wornWearables",
            mapOf(
                WearableType.SHIRT to listOf(
                    WornWearable(WearableType.SHIRT, shirt1Id, UUID.randomUUID(), "Base Shirt"),
                    WornWearable(WearableType.SHIRT, shirt2Id, UUID.randomUUID(), "Top Shirt"),
                ),
            ),
        )

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        BomLayerManagerTab(host = host)
                    }
                }
            }
            composeRule.waitForIdle()

            // Disconnected: header buttons must be disabled.
            val _ = composeRule.onNodeWithTag("bom_open_wardrobe_button").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("bom_rebake_button").assertIsNotEnabled()

            // Connect & idle: controls become enabled.
            composeRule.runOnUiThread {
                setSessionField(host.session, "_state", ConnectionState.CONNECTED)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("bom_open_wardrobe_button").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("bom_rebake_button").assertIsEnabled()

            val _ = composeRule.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(hasTestTag("bom_clear_slot_shirt"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("bom_clear_slot_shirt").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("bom_add_slot_shirt").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("bom_layer_up_$shirt1Id").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("bom_layer_remove_$shirt1Id").assertIsEnabled()

            val _ = composeRule.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(hasTestTag("bom_add_attachment_button"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("bom_add_attachment_button").assertIsEnabled()

            val _ = composeRule.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(hasTestTag("bom_detach_$hatItemId"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("bom_detach_$hatItemId").assertIsEnabled()

            // Mark busy: every control disables.
            composeRule.runOnUiThread {
                setSessionField(host.session, "_isOutfitMutationBusy", true)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("bom_detach_$hatItemId").assertIsNotEnabled()
            val _ = composeRule.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(hasTestTag("bom_add_attachment_button"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("bom_add_attachment_button").assertIsNotEnabled()
            val _ = composeRule.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(hasTestTag("bom_clear_slot_shirt"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("bom_clear_slot_shirt").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("bom_add_slot_shirt").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("bom_layer_up_$shirt1Id").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("bom_layer_remove_$shirt1Id").assertIsNotEnabled()
            val _ = composeRule.onAllNodes(hasScrollToNodeAction())[0].performScrollToNode(hasTestTag("bom_open_wardrobe_button"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("bom_open_wardrobe_button").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("bom_rebake_button").assertIsNotEnabled()

            // Re-enable, open wardrobe picker, and verify picker buttons gate on busy state.
            composeRule.runOnUiThread {
                setSessionField(host.session, "_isOutfitMutationBusy", false)
            }
            composeRule.waitForIdle()
            // The busy toggle recomposes the header in place; bring the
            // button back into the viewport and wait until it is actually
            // enabled before clicking, so the click cannot land on the
            // still-disabled (or scrolled-away) button and never open
            // the picker.
            val _ = composeRule.onAllNodes(hasScrollToNodeAction())[0]
                .performScrollToNode(hasTestTag("bom_open_wardrobe_button"))
            composeRule.waitForIdle()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodes(hasTestTag("bom_open_wardrobe_button") and isEnabled())
                    .fetchSemanticsNodes().isNotEmpty()
            }
            val _ = composeRule.onNodeWithTag("bom_open_wardrobe_button").assertIsEnabled().performClick()
            composeRule.waitForIdle()
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("bom_wardrobe_picker_sheet")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            // Picker candidates are filtered off the main thread
            // (Dispatchers.Default), so waitForIdle does not guarantee the
            // jacket row has been composed yet. Await the node itself, as
            // AsyncInventoryPickersRobolectricTest does for this sheet.
            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithTag("bom_pick_replace_$jacketId")
                    .fetchSemanticsNodes().isNotEmpty()
            }

            val _ = composeRule.onNodeWithTag("bom_pick_replace_$jacketId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("bom_pick_add_$jacketId").assertIsEnabled()

            composeRule.runOnUiThread {
                setSessionField(host.session, "_isOutfitMutationBusy", true)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("bom_pick_replace_$jacketId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("bom_pick_add_$jacketId").assertIsNotEnabled()
        } finally {
            resetSession(host.session)
        }
    }

    @Test
    fun outfitsAppearanceScreenActionBarDisablesWearAddRemoveWhenDisconnectedAndKeepsOverflowEnabled() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionField(host.session, "_inventory", sampleInventory())
        setSessionField(host.session, "_state", ConnectionState.DISCONNECTED)
        setSessionField(host.session, "_isOutfitMutationBusy", false)
        setSessionField(host.session, "_activeOutfitOperationFolderId", null)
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

            val _ = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("outfit_wear_$outfitAId"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfit_wear_$outfitAId").assertIsNotEnabled()
            // Overflow menu and local thumbnail refresh remain enabled offline, while Add, Remove, Rename, and Delete are disabled.
            val _ = composeRule.onNodeWithTag("outfit_more_$outfitAId").assertIsEnabled().performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfit_add_$outfitAId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("outfit_remove_$outfitAId").assertIsNotEnabled()
            val refreshThumbItem = composeRule.onNodeWithTag("outfit_refresh_thumb_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("outfit_rename_$outfitAId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("outfit_delete_$outfitAId").assertIsNotEnabled()
            val _ = refreshThumbItem.requestFocus()
            composeRule.waitForIdle()
            val _ = refreshThumbItem.performKeyInput { pressKey(Key.Escape) }
            composeRule.waitForIdle()

            // Reconnect: Wear, Add, Remove become enabled.
            composeRule.runOnUiThread {
                setSessionField(host.session, "_state", ConnectionState.CONNECTED)
            }
            composeRule.waitForIdle()
            val _ = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("outfit_wear_$outfitAId"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfit_wear_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("outfit_more_$outfitAId").performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfit_add_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("outfit_remove_$outfitAId").assertIsEnabled()
        } finally {
            resetSession(host.session)
        }
    }

    @Test
    fun outfitLookbookSheetActionBarDisablesWearAddRemoveWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionField(host.session, "_inventory", sampleInventory())
        setSessionField(host.session, "_state", ConnectionState.DISCONNECTED)
        setSessionField(host.session, "_isOutfitMutationBusy", false)
        setSessionField(host.session, "_activeOutfitOperationFolderId", null)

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

            val _ = composeRule.onNodeWithTag("lookbook_outfit_wear_$outfitAId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_add_$outfitAId").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_remove_$outfitAId").assertIsNotEnabled()

            composeRule.runOnUiThread {
                setSessionField(host.session, "_state", ConnectionState.CONNECTED)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("lookbook_outfit_wear_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_add_$outfitAId").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("lookbook_outfit_remove_$outfitAId").assertIsEnabled()
        } finally {
            resetSession(host.session)
        }
    }

    @Test
    fun inventoryScreenActionBarDisablesWearAddRemoveWhenDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionField(host.session, "_inventory", sampleInventory())
        setSessionField(host.session, "_state", ConnectionState.DISCONNECTED)
        setSessionField(host.session, "_isOutfitMutationBusy", false)
        setSessionField(host.session, "_activeOutfitOperationFolderId", null)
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

            // Navigate into Clothing folder so OutfitFolderActionBar is shown.
            val _ = composeRule.onNodeWithText("Clothing").performClick()
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_wear_current_folder").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_add_current_folder").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("inventory_remove_current_folder").assertIsNotEnabled()

            composeRule.runOnUiThread {
                setSessionField(host.session, "_state", ConnectionState.CONNECTED)
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("inventory_wear_current_folder").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("inventory_add_current_folder").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("inventory_remove_current_folder").assertIsEnabled()
        } finally {
            resetSession(host.session)
        }
    }

    @Test
    fun renameOutfitDialogDisablesConfirmOnDisconnectAndBusy() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionField(host.session, "_inventory", sampleInventory())
        setSessionField(host.session, "_state", ConnectionState.CONNECTED)
        setSessionField(host.session, "_isOutfitMutationBusy", false)
        setSessionField(host.session, "_activeOutfitOperationFolderId", null)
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

            val _ = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("outfit_more_$outfitAId"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfit_more_$outfitAId").performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfit_rename_$outfitAId").performClick()
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("rename_outfit_confirm").assertIsEnabled()

            composeRule.runOnUiThread { setSessionField(host.session, "_isOutfitMutationBusy", true) }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("rename_outfit_confirm").assertIsNotEnabled()

            composeRule.runOnUiThread { setSessionField(host.session, "_isOutfitMutationBusy", false) }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("rename_outfit_confirm").assertIsEnabled()

            composeRule.runOnUiThread { setSessionField(host.session, "_state", ConnectionState.DISCONNECTED) }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("rename_outfit_confirm").assertIsNotEnabled()

            composeRule.runOnUiThread { setSessionField(host.session, "_state", ConnectionState.CONNECTED) }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("rename_outfit_confirm").assertIsEnabled()
        } finally {
            resetSession(host.session)
        }
    }

    @Test
    fun deleteOutfitDialogDisablesConfirmOnDisconnectAndBusy() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionField(host.session, "_inventory", sampleInventory())
        setSessionField(host.session, "_state", ConnectionState.CONNECTED)
        setSessionField(host.session, "_isOutfitMutationBusy", false)
        setSessionField(host.session, "_activeOutfitOperationFolderId", null)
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

            val _ = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("outfit_more_$outfitAId"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfit_more_$outfitAId").performClick()
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfit_delete_$outfitAId").performClick()
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("delete_outfit_confirm").assertIsEnabled()

            composeRule.runOnUiThread { setSessionField(host.session, "_isOutfitMutationBusy", true) }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("delete_outfit_confirm").assertIsNotEnabled()

            composeRule.runOnUiThread {
                setSessionField(host.session, "_isOutfitMutationBusy", false)
                setSessionField(host.session, "_state", ConnectionState.DISCONNECTED)
            }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("delete_outfit_confirm").assertIsNotEnabled()

            composeRule.runOnUiThread { setSessionField(host.session, "_state", ConnectionState.CONNECTED) }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("delete_outfit_confirm").assertIsEnabled()
        } finally {
            resetSession(host.session)
        }
    }

    @Test
    fun quickStripDialogDisablesConfirmOnDisconnectAndBusy() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionField(host.session, "_inventory", sampleInventory())
        setSessionField(host.session, "_state", ConnectionState.CONNECTED)
        setSessionField(host.session, "_isOutfitMutationBusy", false)
        setSessionField(host.session, "_activeOutfitOperationFolderId", null)
        setSessionField(
            host.session,
            "_wornWearables",
            mapOf(
                WearableType.SHIRT to listOf(
                    WornWearable(WearableType.SHIRT, shirt1Id, UUID.randomUUID(), "Base Shirt"),
                ),
            ),
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_OUTFITS, "outfits")

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                    LinkpointTheme(palette = Palettes.ALL.first()) {
                        OutfitsAppearanceScreen(host = host)
                    }
                }
            }
            composeRule.waitForIdle()

            val _ = composeRule.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag("outfits_remove_all_clothes_button"))
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("outfits_remove_all_clothes_button").performClick()
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("quick_strip_confirm_button").assertIsEnabled()

            composeRule.runOnUiThread { setSessionField(host.session, "_isOutfitMutationBusy", true) }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("quick_strip_confirm_button").assertIsNotEnabled()

            composeRule.runOnUiThread {
                setSessionField(host.session, "_isOutfitMutationBusy", false)
                setSessionField(host.session, "_state", ConnectionState.DISCONNECTED)
            }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("quick_strip_confirm_button").assertIsNotEnabled()

            composeRule.runOnUiThread { setSessionField(host.session, "_state", ConnectionState.CONNECTED) }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("quick_strip_confirm_button").assertIsEnabled()
        } finally {
            resetSession(host.session)
        }
    }
}
