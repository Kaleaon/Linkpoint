package app.linkpoint.viewer.ui

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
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
class GroupNoticeAttachmentPickerRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun makeItem(
        name: String,
        parentId: UUID,
        assetType: Int = InventoryActionLogic.ASSET_LANDMARK,
        ownerMask: Long = InventoryItem.PERM_COPY or InventoryItem.PERM_MODIFY or InventoryItem.PERM_TRANSFER,
        description: String = "",
    ): InventoryItem = InventoryItem(
        id = UUID.randomUUID(),
        parentId = parentId,
        name = name,
        assetId = UUID.randomUUID(),
        assetType = assetType,
        invType = 0,
        description = description,
        ownerMask = ownerMask,
    )

    @Test
    fun browsesUnloadedFolderWithBreadcrumbsHidesFolderShareAndSelectsEligibleItem() {
        val rootId = UUID.randomUUID()
        val eventsId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val events = InventoryFolder(id = eventsId, parentId = rootId, name = "Events", typeDefault = -1, version = 1)
        val giftObject = makeItem("Event Gift Box", eventsId, assetType = InventoryActionLogic.ASSET_OBJECT)

        var state by mutableStateOf(
            InventoryState(
                rootId = rootId,
                folders = mapOf(rootId to root, eventsId to events),
                items = emptyMap(),
                loaded = setOf(rootId),
            ),
        )
        val fetchedFolders = mutableListOf<UUID>()
        val selected = mutableListOf<InventoryItem>()
        var dismissed = 0

        composeRule.setContent {
            MaterialTheme {
                GroupNoticeAttachmentPickerSheetContent(
                    inv = state,
                    isConnected = true,
                    onFetchFolder = { folderId ->
                        fetchedFolders += folderId
                        if (folderId == eventsId) {
                            state = state.copy(
                                items = state.items + (eventsId to listOf(giftObject)),
                                loaded = state.loaded + eventsId,
                            )
                        }
                    },
                    onSelectItem = { item -> selected += item },
                    onDismiss = { dismissed++ },
                )
            }
        }

        // Minimum 48dp touch targets and no per-folder share button in group notice mode.
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_close").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_refresh").assertHeightIsAtLeast(48.dp)
        assertTrue(
            composeRule.onAllNodesWithTag("group_notice_attachment_picker_share_folder_$eventsId")
                .fetchSemanticsNodes()
                .isEmpty(),
        )

        // Tap into unloaded Events folder; triggers onFetchFolder and shows breadcrumb + up button.
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_folder_$eventsId")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(eventsId), fetchedFolders)
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_breadcrumbs")
            .assertTextContains("Events", substring = true)
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_up")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)

        // Select the eligible Copy + Transfer item.
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_item_${giftObject.id}")
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(listOf(giftObject), selected)
        assertEquals(1, dismissed)
    }

    @Test
    fun blocksIneligibleItemsWithClearInlineReason() {
        val rootId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val noCopyItem = makeItem("Unique Trophy", rootId, ownerMask = InventoryItem.PERM_TRANSFER)
        val noTransferItem = makeItem("Bound Ring", rootId, ownerMask = InventoryItem.PERM_COPY)
        val linkItem = makeItem("Outfit Link", rootId, assetType = InventoryActionLogic.ASSET_LINK)

        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to root),
            items = mapOf(rootId to listOf(noCopyItem, noTransferItem, linkItem)),
            loaded = setOf(rootId),
        )
        val selected = mutableListOf<InventoryItem>()

        composeRule.setContent {
            MaterialTheme {
                GroupNoticeAttachmentPickerSheetContent(
                    inv = state,
                    isConnected = true,
                    onFetchFolder = {},
                    onSelectItem = { selected += it },
                    onDismiss = {},
                )
            }
        }

        // No Copy item is blocked with Copy and Transfer explanation.
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_list")
            .performScrollToNode(hasTestTag("group_notice_attachment_picker_item_${noCopyItem.id}"))
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_item_${noCopyItem.id}").performClick()
        assertTrue(selected.isEmpty())
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_feedback_banner")
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("Copy and Transfer", substring = true, ignoreCase = true)))

        // No Transfer item is blocked with Copy and Transfer explanation.
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_list")
            .performScrollToNode(hasTestTag("group_notice_attachment_picker_item_${noTransferItem.id}"))
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_item_${noTransferItem.id}").performClick()
        assertTrue(selected.isEmpty())
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_feedback_banner")
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("Copy and Transfer", substring = true, ignoreCase = true)))

        // Inventory link is blocked with link explanation.
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_list")
            .performScrollToNode(hasTestTag("group_notice_attachment_picker_item_${linkItem.id}"))
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_item_${linkItem.id}").performClick()
        assertTrue(selected.isEmpty())
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_feedback_banner")
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasText("link", substring = true, ignoreCase = true)))
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun postGroupNoticeDialogPreservesSubjectAndBodyAcrossPickerAndSendsSelectedAttachment() {
        val rootId = UUID.randomUUID()
        val landmarksId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val landmarks = InventoryFolder(id = landmarksId, parentId = rootId, name = "Landmarks", typeDefault = 3, version = 1)
        val sunsetBeach = makeItem(
            name = "Sunset Beach",
            parentId = landmarksId,
            assetType = InventoryActionLogic.ASSET_LANDMARK,
            description = "Evening concert venue",
        )
        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to root, landmarksId to landmarks),
            items = mapOf(landmarksId to listOf(sunsetBeach)),
            loaded = setOf(rootId, landmarksId),
        )

        var sentSubject: String? = null
        var sentBody: String? = null
        var sentAttachment: InventoryItem? = null
        var dialogDismissed = 0

        composeRule.setContent {
            MaterialTheme {
                PostGroupNoticeDialogContent(
                    inv = state,
                    onSendNotice = { subject, body, attachment ->
                        sentSubject = subject
                        sentBody = body
                        sentAttachment = attachment
                        Result.success(Unit)
                    },
                    onDismiss = { dialogDismissed++ },
                    attachmentPickerSheet = { onSelectItem, onDismissPicker ->
                        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                        ThemedBottomSheet(
                            onDismissRequest = onDismissPicker,
                            sheetState = sheetState,
                            paneTitleText = "Attach Inventory Item",
                            modifier = Modifier.testTag("group_notice_attachment_picker_sheet"),
                        ) {
                            GroupNoticeAttachmentPickerSheetContent(
                                inv = state,
                                isConnected = true,
                                onFetchFolder = {},
                                onSelectItem = onSelectItem,
                                onDismiss = onDismissPicker,
                            )
                        }
                    },
                )
            }
        }

        // Type subject and body before opening picker.
        composeRule.onNodeWithTag("group_post_notice_subject").performTextInput("Beach Party")
        composeRule.onNodeWithTag("group_post_notice_body").performTextInput("Join us at 7pm SLT!")

        // Open picker, then close without selecting -> typed subject and body remain intact.
        val _ = composeRule.onNodeWithTag("group_post_notice_pick_attachment")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_close")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_post_notice_subject").assertTextContains("Beach Party")
        val _ = composeRule.onNodeWithTag("group_post_notice_body").assertTextContains("Join us at 7pm SLT!")

        // Reopen picker, search globally for "sunset", and select Sunset Beach.
        val _ = composeRule.onNodeWithTag("group_post_notice_pick_attachment").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_notice_attachment_picker_search").performTextInput("sunset")
        // Search filtering runs off the main thread; wait for the result row to
        // be composed (and the sheet to settle at its expanded height) instead
        // of asserting display immediately after waitForIdle.
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("group_notice_attachment_picker_item_${sunsetBeach.id}")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_item_${sunsetBeach.id}")
            .performScrollTo()
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Attachment is populated and subject/body are still intact.
        val _ = composeRule.onNodeWithTag("group_post_notice_attachment_name")
            .assertTextContains("Sunset Beach")
        val _ = composeRule.onNodeWithTag("group_post_notice_subject").assertTextContains("Beach Party")
        val _ = composeRule.onNodeWithTag("group_post_notice_body").assertTextContains("Join us at 7pm SLT!")

        // Send notice and verify callback received exact subject, body, and attachment.
        val _ = composeRule.onNodeWithTag("group_post_notice_send").performClick()
        assertEquals("Beach Party", sentSubject)
        assertEquals("Join us at 7pm SLT!", sentBody)
        assertEquals(sunsetBeach, sentAttachment)
        assertEquals(1, dialogDismissed)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun postGroupNoticeDialogShowsInlineErrorAndPreservesDraftOnSendFailure() {
        val rootId = UUID.randomUUID()
        val root = InventoryFolder(id = rootId, parentId = null, name = "My Inventory", typeDefault = 8, version = 1)
        val landmark = makeItem(
            name = "Club Rooftop",
            parentId = rootId,
            assetType = InventoryActionLogic.ASSET_LANDMARK,
            description = "Rooftop venue",
        )
        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(rootId to root),
            items = mapOf(rootId to listOf(landmark)),
            loaded = setOf(rootId),
        )

        var nextResult: Result<Unit> = Result.failure(IllegalStateException("Not connected to Second Life"))
        var dialogDismissed = 0
        var sendAttempts = 0

        composeRule.setContent {
            MaterialTheme {
                PostGroupNoticeDialogContent(
                    inv = state,
                    onSendNotice = { _, _, _ ->
                        sendAttempts++
                        nextResult
                    },
                    onDismiss = { dialogDismissed++ },
                    attachmentPickerSheet = { onSelectItem, onDismissPicker ->
                        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
                        ThemedBottomSheet(
                            onDismissRequest = onDismissPicker,
                            sheetState = sheetState,
                            paneTitleText = "Attach Inventory Item",
                            modifier = Modifier.testTag("group_notice_attachment_picker_sheet"),
                        ) {
                            GroupNoticeAttachmentPickerSheetContent(
                                inv = state,
                                isConnected = true,
                                onFetchFolder = {},
                                onSelectItem = onSelectItem,
                                onDismiss = onDismissPicker,
                            )
                        }
                    },
                )
            }
        }

        // Compose draft with subject, body, and attachment.
        composeRule.onNodeWithTag("group_post_notice_subject").performTextInput("Weekly Meetup")
        composeRule.onNodeWithTag("group_post_notice_body").performTextInput("See everyone at the rooftop!")
        val _ = composeRule.onNodeWithTag("group_post_notice_pick_attachment").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_notice_attachment_picker_item_${landmark.id}")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // First send fails with explicit message -> dialog stays open, draft preserved, error shown inline.
        val _ = composeRule.onNodeWithTag("group_post_notice_send").performClick()
        composeRule.waitForIdle()
        assertEquals(1, sendAttempts)
        assertEquals(0, dialogDismissed)
        val _ = composeRule.onNodeWithTag("group_post_notice_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Not connected to a simulator.")
        val _ = composeRule.onNodeWithTag("group_post_notice_subject").assertTextContains("Weekly Meetup")
        val _ = composeRule.onNodeWithTag("group_post_notice_body").assertTextContains("See everyone at the rooftop!")
        val _ = composeRule.onNodeWithTag("group_post_notice_attachment_name").assertTextContains("Club Rooftop")

        // Second send fails with blank/null exception message -> localized fallback copy is shown.
        nextResult = Result.failure(RuntimeException())
        val _ = composeRule.onNodeWithTag("group_post_notice_send").performClick()
        composeRule.waitForIdle()
        assertEquals(2, sendAttempts)
        assertEquals(0, dialogDismissed)
        val _ = composeRule.onNodeWithTag("group_post_notice_error")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("Failed to send group notice.")
        val _ = composeRule.onNodeWithTag("group_post_notice_subject").assertTextContains("Weekly Meetup")
        val _ = composeRule.onNodeWithTag("group_post_notice_body").assertTextContains("See everyone at the rooftop!")
        val _ = composeRule.onNodeWithTag("group_post_notice_attachment_name").assertTextContains("Club Rooftop")

        // Retry succeeds -> dialog dismisses cleanly.
        nextResult = Result.success(Unit)
        val _ = composeRule.onNodeWithTag("group_post_notice_send").performClick()
        composeRule.waitForIdle()
        assertEquals(3, sendAttempts)
        assertEquals(1, dialogDismissed)
    }
}
