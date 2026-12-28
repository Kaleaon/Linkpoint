package app.linkpoint.viewer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.viewer.TestLinkpointApp
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class InventorySharePickerSheetRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun awaitNodeWithTag(tag: String) {
        // Search results are computed off the main thread (Dispatchers.Default) after a
        // coalescing delay, so waitForIdle() can return before they are applied.
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun makeItem(
        name: String,
        parentId: UUID,
        assetType: Int = InventoryActionLogic.ASSET_LANDMARK,
        ownerMask: Long = InventoryItem.PERM_COPY or InventoryItem.PERM_MODIFY or InventoryItem.PERM_TRANSFER,
    ): InventoryItem = InventoryItem(
        id = UUID.randomUUID(),
        parentId = parentId,
        name = name,
        assetId = UUID.randomUUID(),
        assetType = assetType,
        invType = 0,
        description = "",
        ownerMask = ownerMask,
    )

    @Test
    fun shareableItemRequiresExplicitShareButtonAndConfirmationAndPreserves48dpTouchTargets() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val giftsId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val gifts = InventoryFolder(id = giftsId, parentId = rootId, name = "Gifts", typeDefault = -1, version = 1)
        val landmark = makeItem("Harbor Landmark", giftsId)
        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to root, giftsId to gifts),
            items = mapOf(giftsId to listOf(landmark)),
            loaded = setOf(rootId, giftsId),
        )

        val sharedItems = mutableListOf<Pair<UUID, UUID>>()
        val feedback = mutableListOf<Pair<String, Boolean>>()
        var dismissed = 0

        composeRule.setContent {
            MaterialTheme {
                InventorySharePickerSheetContent(
                    inv = state,
                    isConnected = true,
                    selfId = selfId,
                    recipientId = peerId,
                    recipientName = "Alex Resident",
                    onFetchFolder = {},
                    onFetchSubtree = {},
                    onShareItem = { itemId, recipientId, _ -> sharedItems += itemId to recipientId },
                    onShareFolder = { _, _, _ -> },
                    onReportFeedback = { msg, err -> feedback += msg to err },
                    onDismiss = { dismissed++ },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("inventory_share_picker_close").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("inventory_share_picker_refresh").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("inventory_share_picker_share_folder_$giftsId").assertHeightIsAtLeast(48.dp)

        // Search directly for the landmark across loaded folders.
        composeRule.onNodeWithTag("inventory_share_picker_search").performTextInput("Harbor")
        awaitNodeWithTag("inventory_share_picker_item_${landmark.id}")
        val itemRow = composeRule.onNodeWithTag("inventory_share_picker_item_${landmark.id}")
        val _ = itemRow.assertHeightIsAtLeast(48.dp)
        // Tapping the row itself does not accidentally send.
        val _ = itemRow.performClick()
        assertTrue(sharedItems.isEmpty())
        assertEquals(0, dismissed)

        // Tapping the explicit 48dp trailing Share button opens confirmation before sending.
        val shareBtn = composeRule.onNodeWithTag("inventory_share_picker_share_item_${landmark.id}")
        val _ = shareBtn.assertHeightIsAtLeast(48.dp).performClick()
        assertTrue(sharedItems.isEmpty())
        val _ = composeRule.onNodeWithTag("inventory_share_picker_item_confirm_body").assertIsDisplayed()

        // Confirming dispatches the share and dismisses the sheet.
        val _ = composeRule.onNodeWithTag("inventory_share_picker_item_confirm")
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
            .performClick()

        assertEquals(listOf(landmark.id to peerId), sharedItems)
        assertEquals(1, dismissed)
        assertEquals(1, feedback.size)
        assertTrue(feedback.first().first.contains("Harbor Landmark"))
        assertEquals(false, feedback.first().second)
    }

    @Test
    fun noCopyItemRequiresConfirmationAndRestrictedItemsShowClearExplanation() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val noCopyItem = makeItem("Unique Trophy", rootId, ownerMask = InventoryItem.PERM_TRANSFER)
        val noTransferItem = makeItem("Bound Ring", rootId, ownerMask = InventoryItem.PERM_COPY)
        val linkItem = makeItem("Worn Link", rootId, assetType = InventoryActionLogic.ASSET_LINK)

        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to root),
            items = mapOf(rootId to listOf(noCopyItem, noTransferItem, linkItem)),
            loaded = setOf(rootId),
        )

        val sharedItems = mutableListOf<UUID>()

        composeRule.setContent {
            MaterialTheme {
                InventorySharePickerSheetContent(
                    inv = state,
                    isConnected = true,
                    selfId = selfId,
                    recipientId = peerId,
                    recipientName = "Morgan Resident",
                    onFetchFolder = {},
                    onFetchSubtree = {},
                    onShareItem = { itemId, _, _ -> sharedItems += itemId },
                    onShareFolder = { _, _, _ -> },
                    onReportFeedback = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        // Tapping a no-transfer item blocks sending and displays clear explanation.
        val _ = composeRule.onNodeWithTag("inventory_share_picker_item_${noTransferItem.id}").performClick()
        assertTrue(sharedItems.isEmpty())
        val _ = composeRule.onNodeWithTag("inventory_share_picker_feedback_banner")
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("not transferable", substring = true, ignoreCase = true)))

        // Tapping an inventory link blocks sending and displays link explanation.
        val _ = composeRule.onNodeWithTag("inventory_share_picker_list")
            .performScrollToNode(hasTestTag("inventory_share_picker_item_${linkItem.id}"))
        val _ = composeRule.onNodeWithTag("inventory_share_picker_item_${linkItem.id}").performClick()
        assertTrue(sharedItems.isEmpty())
        val _ = composeRule.onNodeWithTag("inventory_share_picker_feedback_banner")
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("link", substring = true, ignoreCase = true)))

        // Tapping a no-copy item's share button opens confirmation dialog without sending yet.
        val _ = composeRule.onNodeWithTag("inventory_share_picker_list")
            .performScrollToNode(hasTestTag("inventory_share_picker_share_item_${noCopyItem.id}"))
        val _ = composeRule.onNodeWithTag("inventory_share_picker_share_item_${noCopyItem.id}").performClick()
        assertTrue(sharedItems.isEmpty())
        val _ = composeRule.onNodeWithTag("inventory_share_picker_nocopy_body").assertIsDisplayed()
        val confirmBtn = composeRule.onNodeWithTag("inventory_share_picker_nocopy_confirm")
        val _ = confirmBtn.assertHeightIsAtLeast(48.dp).assertIsEnabled().performClick()

        assertEquals(listOf(noCopyItem.id), sharedItems)
    }

    @Test
    fun folderWithUnloadedSubfolderPrefetchesAndBlocksIfNestedItemIsNonTransferable() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val packId = UUID.randomUUID()
        val nestedId = UUID.randomUUID()

        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val pack = InventoryFolder(id = packId, parentId = rootId, name = "Outfit Pack", typeDefault = -1, version = 1)
        val nested = InventoryFolder(id = nestedId, parentId = packId, name = "Accessories", typeDefault = -1, version = 1)
        val nestedNoTransfer = makeItem("No-Trans Hat", nestedId, ownerMask = InventoryItem.PERM_COPY)

        var state by mutableStateOf(
            InventoryState(
                rootId = rootId,
                folders = mapOf(rootId to root, packId to pack, nestedId to nested),
                items = emptyMap(),
                loaded = setOf(rootId, packId),
            ),
        )
        val prefetchedFolders = mutableListOf<UUID>()
        val sharedFolders = mutableListOf<UUID>()

        composeRule.setContent {
            MaterialTheme {
                InventorySharePickerSheetContent(
                    inv = state,
                    isConnected = true,
                    selfId = selfId,
                    recipientId = peerId,
                    recipientName = "Sam Resident",
                    onFetchFolder = {},
                    onFetchSubtree = { fid ->
                        prefetchedFolders += fid
                        state = state.copy(
                            items = state.items + (nestedId to listOf(nestedNoTransfer)),
                            loaded = state.loaded + nestedId,
                        )
                    },
                    onShareItem = { _, _, _ -> },
                    onShareFolder = { fid, _, _ -> sharedFolders += fid },
                    onReportFeedback = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("inventory_share_picker_share_folder_$packId").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(packId), prefetchedFolders)
        val _ = composeRule.onNodeWithTag("inventory_share_picker_confirm_blocked")
            .assertIsDisplayed()
            .assertTextContains("non-transferable", substring = true, ignoreCase = true)
        val _ = composeRule.onNodeWithTag("inventory_share_picker_folder_confirm").assertIsNotEnabled()
        assertTrue(sharedFolders.isEmpty())
    }

    @Test
    fun disconnectedStateShowsGuardBannerAndBlocksSharing() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val item = makeItem("Landmark", rootId)
        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to root),
            items = mapOf(rootId to listOf(item)),
            loaded = setOf(rootId),
        )
        val shared = mutableListOf<UUID>()

        composeRule.setContent {
            MaterialTheme {
                InventorySharePickerSheetContent(
                    inv = state,
                    isConnected = false,
                    selfId = selfId,
                    recipientId = peerId,
                    recipientName = "Taylor Resident",
                    onFetchFolder = {},
                    onFetchSubtree = {},
                    onShareItem = { id, _, _ -> shared += id },
                    onShareFolder = { _, _, _ -> },
                    onReportFeedback = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("inventory_share_picker_guard_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_share_item_${item.id}").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_item_${item.id}").performClick()
        assertTrue(shared.isEmpty())
    }

    @Test
    fun folderContainingNoCopyItemShowsNoCopyWarningAndDispatchesOnConfirm() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val boxId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val box = InventoryFolder(id = boxId, parentId = rootId, name = "Gift Box", typeDefault = -1, version = 1)
        val noCopyItem = makeItem("One-of-a-Kind Lamp", boxId, ownerMask = InventoryItem.PERM_TRANSFER)
        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to root, boxId to box),
            items = mapOf(boxId to listOf(noCopyItem)),
            loaded = setOf(rootId, boxId),
        )
        val sharedFolders = mutableListOf<Pair<UUID, UUID>>()
        val feedback = mutableListOf<Pair<String, Boolean>>()
        var dismissed = 0

        composeRule.setContent {
            MaterialTheme {
                InventorySharePickerSheetContent(
                    inv = state,
                    isConnected = true,
                    selfId = selfId,
                    recipientId = peerId,
                    recipientName = "Jordan Resident",
                    onFetchFolder = {},
                    onFetchSubtree = {},
                    onShareItem = { _, _, _ -> },
                    onShareFolder = { folderId, recipientId, _ -> sharedFolders += folderId to recipientId },
                    onReportFeedback = { msg, err -> feedback += msg to err },
                    onDismiss = { dismissed++ },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("inventory_share_picker_share_folder_$boxId").performClick()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_nocopy_body").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_folder_confirm")
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(boxId to peerId), sharedFolders)
        assertEquals(1, dismissed)
        assertEquals(1, feedback.size)
        assertTrue(feedback.first().first.contains("Gift Box"))
        assertEquals(false, feedback.first().second)
    }

    @Test
    fun folderFetchErrorShowsRetryBannerAndRecoversOnRetry() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val recoveredItem = makeItem("Recovered Landmark", rootId)

        var state by mutableStateOf(
            InventoryState(
                rootId = rootId,
                folders = mapOf(rootId to root),
                items = emptyMap(),
                loaded = emptySet(),
            ),
        )
        var attempts = 0

        composeRule.setContent {
            MaterialTheme {
                InventorySharePickerSheetContent(
                    inv = state,
                    isConnected = true,
                    selfId = selfId,
                    recipientId = peerId,
                    recipientName = "Casey Resident",
                    onFetchFolder = { fid ->
                        attempts++
                        if (attempts == 1) {
                            throw IllegalStateException("Grid inventory timeout")
                        }
                        state = state.copy(
                            items = mapOf(fid to listOf(recoveredItem)),
                            loaded = setOf(fid),
                        )
                    },
                    onFetchSubtree = {},
                    onShareItem = { _, _, _ -> },
                    onShareFolder = { _, _, _ -> },
                    onReportFeedback = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        composeRule.waitForIdle()
        assertEquals(1, attempts)
        val _ = composeRule.onNodeWithTag("inventory_share_picker_folder_error_banner")
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("Grid inventory timeout", substring = true)))
        composeRule.onNodeWithText("No inventory items or folders here.").assertDoesNotExist()

        val _ = composeRule.onNodeWithText("Retry")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(2, attempts)
        composeRule.onNodeWithTag("inventory_share_picker_folder_error_banner").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_item_${recoveredItem.id}").assertIsDisplayed()
    }

    @Test
    fun folderShareShowsRunningProgressBannerUntilComplete() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val packId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val pack = InventoryFolder(id = packId, parentId = rootId, name = "Party Pack", typeDefault = -1, version = 1)
        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to root, packId to pack),
            items = emptyMap(),
            loaded = setOf(rootId, packId),
        )
        val shareGate = CompletableDeferred<Unit>()
        var dismissed = 0

        composeRule.setContent {
            MaterialTheme {
                InventorySharePickerSheetContent(
                    inv = state,
                    isConnected = true,
                    selfId = selfId,
                    recipientId = peerId,
                    recipientName = "Riley Resident",
                    onFetchFolder = {},
                    onFetchSubtree = {},
                    onShareItem = { _, _, _ -> },
                    onShareFolder = { _, _, _ -> shareGate.await() },
                    onReportFeedback = { _, _ -> },
                    onDismiss = { dismissed++ },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("inventory_share_picker_share_folder_$packId").performClick()
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false
        val _ = composeRule.onNodeWithTag("inventory_share_picker_folder_confirm").performClick()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()

        val _ = composeRule.onNodeWithTag("inventory_share_picker_feedback_banner")
            .assertIsDisplayed()
            .assertContentDescriptionContains("Party Pack", substring = true)
        assertEquals(0, dismissed)

        val _ = shareGate.complete(Unit)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertEquals(1, dismissed)
    }

    @Test
    fun searchClearButtonAppearsWhenNonEmptyAndClearsQuery() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val giftsId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val gifts = InventoryFolder(id = giftsId, parentId = rootId, name = "Gifts", typeDefault = -1, version = 1)
        val landmark = makeItem("Harbor Landmark", giftsId)
        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to root, giftsId to gifts),
            items = mapOf(giftsId to listOf(landmark)),
            loaded = setOf(rootId, giftsId),
        )

        composeRule.setContent {
            MaterialTheme {
                InventorySharePickerSheetContent(
                    inv = state,
                    isConnected = true,
                    selfId = selfId,
                    recipientId = peerId,
                    recipientName = "Alex Resident",
                    onFetchFolder = {},
                    onFetchSubtree = {},
                    onShareItem = { _, _, _ -> },
                    onShareFolder = { _, _, _ -> },
                    onReportFeedback = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("inventory_share_picker_search_clear").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_share_picker_search").performTextInput("Harbor")
        awaitNodeWithTag("inventory_share_picker_item_${landmark.id}")
        val _ = composeRule.onNodeWithTag("inventory_share_picker_item_${landmark.id}").assertIsDisplayed()

        val _ = composeRule.onNodeWithTag("inventory_share_picker_search_clear")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_share_picker_search_clear").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_folder_$giftsId").assertIsDisplayed()
    }

    @Test
    fun searchHidesLibraryFolderAndUpReturnsToMyInventory() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val giftsId = UUID.randomUUID()
        val detachedId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libTexturesId = UUID.randomUUID()

        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val gifts = InventoryFolder(id = giftsId, parentId = rootId, name = "Personal Textures", typeDefault = -1, version = 1)
        val detached = InventoryFolder(id = detachedId, parentId = null, name = "Detached Textures", typeDefault = -1, version = 1)
        val libRoot = InventoryFolder(id = libRootId, parentId = null, name = "Library", typeDefault = 8, version = 1)
        val libTextures = InventoryFolder(id = libTexturesId, parentId = libRootId, name = "Library Textures", typeDefault = -1, version = 1)
        val giftItem = makeItem("Sunset Texture", giftsId)
        val detachedItem = makeItem("Orphan Texture", detachedId)
        val libItem = makeItem("Starter Texture", libTexturesId)

        val state = InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            folders = mapOf(
                rootId to root,
                giftsId to gifts,
                detachedId to detached,
                libRootId to libRoot,
                libTexturesId to libTextures,
            ),
            items = mapOf(
                giftsId to listOf(giftItem),
                detachedId to listOf(detachedItem),
                libTexturesId to listOf(libItem),
            ),
            loaded = setOf(rootId, giftsId, detachedId, libRootId, libTexturesId),
        )

        composeRule.setContent {
            MaterialTheme {
                InventorySharePickerSheetContent(
                    inv = state,
                    isConnected = true,
                    selfId = selfId,
                    recipientId = peerId,
                    recipientName = "Casey Resident",
                    onFetchFolder = {},
                    onFetchSubtree = {},
                    onShareItem = { _, _, _ -> },
                    onShareFolder = { _, _, _ -> },
                    onReportFeedback = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        // At My Inventory root, Up button is hidden and personal child folder is shown.
        composeRule.onNodeWithTag("inventory_share_picker_up").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_folder_$giftsId").assertIsDisplayed()

        // Searching for "Textures" hides the Library folder and its item while showing personal matches.
        composeRule.onNodeWithTag("inventory_share_picker_search").performTextInput("Textures")
        awaitNodeWithTag("inventory_share_picker_folder_$giftsId")
        composeRule.onNodeWithTag("inventory_share_picker_folder_$libTexturesId").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_share_picker_item_${libItem.id}").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_folder_$giftsId").assertIsDisplayed()

        // Tapping into the personal subfolder enters it and pressing Up returns to My Inventory.
        val _ = composeRule.onNodeWithTag("inventory_share_picker_folder_$giftsId")
            .assertIsDisplayed()
        val _ = composeRule.onNode(hasText("Personal Textures")).performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_item_${giftItem.id}").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_up")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_share_picker_up").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_folder_$giftsId").assertIsDisplayed()

        // Entering a detached folder (parentId == null) still shows Up and returns to My Inventory.
        composeRule.onNodeWithTag("inventory_share_picker_search").performTextInput("Detached")
        awaitNodeWithTag("inventory_share_picker_folder_$detachedId")
        val _ = composeRule.onNode(hasText("Detached Textures")).performClick()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_item_${detachedItem.id}").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_up")
            .assertIsDisplayed()
            .performClick()

        composeRule.onNodeWithTag("inventory_share_picker_up").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_folder_$giftsId").assertIsDisplayed()
    }

    @Test
    fun manualRefreshFetchesCurrentFolderOnceWithoutRefetchingLoadedFoldersOnNavigationOrReconnect() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val giftsId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val gifts = InventoryFolder(id = giftsId, parentId = rootId, name = "Gifts", typeDefault = -1, version = 1)
        val giftItem = makeItem("Harbor Landmark", giftsId)
        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to root, giftsId to gifts),
            items = mapOf(giftsId to listOf(giftItem)),
            loaded = setOf(rootId, giftsId),
        )
        var connected by mutableStateOf(true)
        val fetchedFolders = mutableListOf<UUID>()

        composeRule.setContent {
            MaterialTheme {
                InventorySharePickerSheetContent(
                    inv = state,
                    isConnected = connected,
                    selfId = selfId,
                    recipientId = peerId,
                    recipientName = "Alex Resident",
                    onFetchFolder = { fid -> fetchedFolders += fid },
                    onFetchSubtree = {},
                    onShareItem = { _, _, _ -> },
                    onShareFolder = { _, _, _ -> },
                    onReportFeedback = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        composeRule.waitForIdle()
        assertEquals(emptyList<UUID>(), fetchedFolders)

        // Manual refresh forces one fetch on the current loaded folder.
        val _ = composeRule.onNodeWithTag("inventory_share_picker_refresh").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(rootId), fetchedFolders)

        // Navigating into another loaded folder triggers no fetch.
        val _ = composeRule.onNode(hasText("Gifts")).performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_item_${giftItem.id}").assertIsDisplayed()
        assertEquals(listOf(rootId), fetchedFolders)

        // Navigating back up to the loaded root folder triggers no fetch.
        val _ = composeRule.onNodeWithTag("inventory_share_picker_up").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_folder_$giftsId").assertIsDisplayed()
        assertEquals(listOf(rootId), fetchedFolders)

        // Reconnecting after a prior manual refresh does not refetch the loaded folder.
        connected = false
        composeRule.waitForIdle()
        connected = true
        composeRule.waitForIdle()
        assertEquals(listOf(rootId), fetchedFolders)

        // Tapping Refresh again forces one more fetch on the current folder.
        val _ = composeRule.onNodeWithTag("inventory_share_picker_refresh").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(rootId, rootId), fetchedFolders)
    }

    @Test
    fun errorBannerRetryRefetchesOnceWithoutRefetchingOtherLoadedFolders() {
        val selfId = UUID.randomUUID()
        val peerId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val giftsId = UUID.randomUUID()
        val texturesId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val gifts = InventoryFolder(id = giftsId, parentId = rootId, name = "Gifts", typeDefault = -1, version = 1)
        val textures = InventoryFolder(id = texturesId, parentId = rootId, name = "Textures", typeDefault = -1, version = 1)
        val recoveredGift = makeItem("Recovered Gift", giftsId)
        val loadedTexture = makeItem("Sky Texture", texturesId)

        var state by mutableStateOf(
            InventoryState(
                rootId = rootId,
                folders = mapOf(rootId to root, giftsId to gifts, texturesId to textures),
                items = mapOf(texturesId to listOf(loadedTexture)),
                loaded = setOf(rootId, texturesId),
            ),
        )
        val fetchedFolders = mutableListOf<UUID>()
        var giftAttempts = 0

        composeRule.setContent {
            MaterialTheme {
                InventorySharePickerSheetContent(
                    inv = state,
                    isConnected = true,
                    selfId = selfId,
                    recipientId = peerId,
                    recipientName = "Casey Resident",
                    onFetchFolder = { fid ->
                        fetchedFolders += fid
                        if (fid == giftsId) {
                            giftAttempts++
                            if (giftAttempts == 1) {
                                throw IllegalStateException("Grid inventory timeout")
                            }
                            state = state.copy(
                                items = state.items + (giftsId to listOf(recoveredGift)),
                                loaded = state.loaded + giftsId,
                            )
                        }
                    },
                    onFetchSubtree = {},
                    onShareItem = { _, _, _ -> },
                    onShareFolder = { _, _, _ -> },
                    onReportFeedback = { _, _ -> },
                    onDismiss = {},
                )
            }
        }

        composeRule.waitForIdle()
        assertEquals(emptyList<UUID>(), fetchedFolders)

        // Navigating to an unloaded folder fetches once and surfaces the error banner on failure.
        val _ = composeRule.onNode(hasText("Gifts")).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(giftsId), fetchedFolders)
        val _ = composeRule.onNodeWithTag("inventory_share_picker_folder_error_banner").assertIsDisplayed()

        // Tapping Retry refetches once and recovers the folder contents.
        val _ = composeRule.onNodeWithText("Retry").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(giftsId, giftsId), fetchedFolders)
        composeRule.onNodeWithTag("inventory_share_picker_folder_error_banner").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_item_${recoveredGift.id}").assertIsDisplayed()

        // Navigating back to already-loaded folders triggers no additional fetches.
        val _ = composeRule.onNodeWithTag("inventory_share_picker_up").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNode(hasText("Textures")).performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("inventory_share_picker_item_${loadedTexture.id}").assertIsDisplayed()
        assertEquals(listOf(giftsId, giftsId), fetchedFolders)
    }
}
