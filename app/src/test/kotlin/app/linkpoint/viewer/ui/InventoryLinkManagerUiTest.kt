package app.linkpoint.viewer.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import app.linkpoint.core.inventory.BrokenLinkScope
import app.linkpoint.core.inventory.InventoryLinkScanner
import app.linkpoint.core.inventory.LinkBulkFailureKind
import app.linkpoint.core.inventory.LinkBulkOperationError
import app.linkpoint.core.inventory.LinkBulkOperationResult
import app.linkpoint.core.model.InventoryCrawlProgress
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.viewer.TestLinkpointApp
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h1200dp", application = TestLinkpointApp::class)
class InventoryLinkManagerUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val clothingId = UUID.fromString("00000000-0000-4000-8000-000000000005")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
    private val myOutfitsId = UUID.fromString("00000000-0000-4000-8000-000000000048")
    private val summerOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000049")
    private val clubOutfitId = UUID.fromString("00000000-0000-4000-8000-000000000050")

    private val bodyV53 = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000010"),
        parentId = clothingId,
        name = "Maitreya LaraX Body v5.3",
        assetType = InventoryActionLogic.ASSET_CLOTHING,
        invType = 18,
        description = "",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000010"),
        flags = 4,
    )

    private val bodyV60 = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000011"),
        parentId = clothingId,
        name = "Maitreya LaraX Body v6.0",
        assetType = InventoryActionLogic.ASSET_CLOTHING,
        invType = 18,
        description = "",
        assetId = UUID.fromString("20000000-0000-4000-8000-000000000011"),
        flags = 4,
    )

    private val summerLink = InventoryItem(
        id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
        parentId = summerOutfitId,
        name = "Maitreya LaraX Body v5.3",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 18,
        description = "@401",
        assetId = bodyV53.id,
    )

    private val clubLink = InventoryItem(
        id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
        parentId = clubOutfitId,
        name = "Maitreya LaraX Body v5.3",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 18,
        description = "@402",
        assetId = bodyV53.id,
    )

    private val cofLink = InventoryItem(
        id = UUID.fromString("30000000-0000-4000-8000-000000000003"),
        parentId = cofId,
        name = "Maitreya LaraX Body v5.3",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 18,
        description = "@400",
        assetId = bodyV53.id,
    )

    private val brokenOutfitLink = InventoryItem(
        id = UUID.fromString("30000000-0000-4000-8000-000000000090"),
        parentId = summerOutfitId,
        name = "Purged Dress Link",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 18,
        description = "",
        assetId = UUID.fromString("99999999-0000-4000-8000-000000000099"),
    )

    private val brokenClothingLink = InventoryItem(
        id = UUID.fromString("30000000-0000-4000-8000-000000000091"),
        parentId = clothingId,
        name = "Purged Hat Link",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 18,
        description = "",
        assetId = UUID.fromString("99999999-0000-4000-8000-000000000098"),
    )

    private fun sampleState(loadedFolders: Set<UUID>? = null): InventoryState {
        val folders = mapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            clothingId to InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
            trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
            cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            myOutfitsId to InventoryFolder(myOutfitsId, rootId, "My Outfits", 48, 1),
            summerOutfitId to InventoryFolder(summerOutfitId, myOutfitsId, "Summer Casual Outfit", 47, 1),
            clubOutfitId to InventoryFolder(clubOutfitId, myOutfitsId, "Club Neon Outfit", 47, 1),
        )
        return InventoryState(
            rootId = rootId,
            folders = folders,
            items = mapOf(
                clothingId to listOf(bodyV53, bodyV60, brokenClothingLink),
                summerOutfitId to listOf(summerLink, brokenOutfitLink),
                clubOutfitId to listOf(clubLink),
                cofId to listOf(cofLink),
            ),
            loaded = loadedFolders ?: folders.keys,
        )
    }

    @Test
    fun capabilitiesForExposesLinkManagerActionsAppropriately() {
        val state = sampleState()
        val itemCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(bodyV53))
        assertTrue(itemCaps.canFindAllLinks)
        assertTrue(itemCaps.canReplaceLinks)
        assertFalse(itemCaps.canCleanupBrokenLinks)

        val linkCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(summerLink))
        assertTrue(linkCaps.canFindAllLinks)
        assertTrue(linkCaps.canReplaceLinks)

        val outfitsCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(state.folders.getValue(myOutfitsId)))
        assertTrue(outfitsCaps.canFindAllLinks)
        assertFalse(outfitsCaps.canReplaceLinks)
        assertTrue(outfitsCaps.canCleanupBrokenLinks)

        val trashCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(state.folders.getValue(trashId)))
        assertFalse(trashCaps.canFindAllLinks)
        assertFalse(trashCaps.canCleanupBrokenLinks)
    }

    @Test
    fun findLinksTabListsLinksAndTriggersJumpCallbackWith48dpTargets() {
        val state = sampleState()
        val jumped = mutableListOf<InventoryItem>()

        composeRule.setContent {
            MaterialTheme {
                InventoryLinkManagerSheetContent(
                    inv = state,
                    crawlProgress = InventoryCrawlProgress(),
                    request = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.FIND_LINKS,
                        source = linkManagerSourceForItem(state, bodyV53),
                    ),
                    onScanRemainingFolders = {},
                    onJumpToLink = { jumped += it },
                    onReplaceLinks = { _, _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDeleteLinks = { _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDismiss = {},
                    scanDispatcher = Dispatchers.Unconfined,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("link_manager_close").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("link_manager_tab_find").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("link_manager_find_row_${summerLink.id}").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("link_manager_jump_${summerLink.id}")
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(listOf(summerLink.id), jumped.map { it.id })
    }

    @Test
    fun replaceTabDeleteLinksOnlyRequiresConfirmationAndDeletesSelectedLinks() {
        val state = sampleState()
        val deletedBatches = mutableListOf<List<UUID>>()

        composeRule.setContent {
            MaterialTheme {
                InventoryLinkManagerSheetContent(
                    inv = state,
                    crawlProgress = InventoryCrawlProgress(),
                    request = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.REPLACE,
                        source = linkManagerSourceForItem(state, bodyV53),
                    ),
                    onScanRemainingFolders = {},
                    onJumpToLink = {},
                    onReplaceLinks = { _, _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDeleteLinks = { links, _ ->
                        deletedBatches += links.map { it.id }
                        LinkBulkOperationResult(
                            succeededCount = links.size,
                            skippedCount = 1,
                            failedCount = 0,
                            cancelled = false,
                            affectedFolderIds = setOf(summerOutfitId, clubOutfitId),
                        )
                    },
                    onDismiss = {},
                    scanDispatcher = Dispatchers.Unconfined,
                )
            }
        }

        // Toggle Delete links only (FIRE-17695 mode)
        val _ = composeRule.onNodeWithTag("link_manager_delete_only_row").performClick()

        // Primary CTA should now be enabled even without a replacement item and say "Delete 2 Links"
        val _ = composeRule.onNodeWithTag("link_manager_primary_cta")
            .assertIsEnabled()
            .assertTextContains("Delete 2 Links")
            .performClick()

        // Must require explicit confirmation before deleting
        assertTrue(deletedBatches.isEmpty())
        val _ = composeRule.onNodeWithTag("link_manager_confirm_delete_ok").assertIsDisplayed().performClick()

        assertEquals(1, deletedBatches.size)
        assertEquals(setOf(summerLink.id, clubLink.id), deletedBatches[0].toSet())
        val _ = composeRule.onNodeWithTag("link_manager_result_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("link_manager_result_summary")
            .assertIsDisplayed()
            .assertTextContains("Done: 2 succeeded, 1 skipped, 0 failed.")
    }

    @Test
    fun brokenLinksTabShowsUnloadedWarningFiltersScopeAndHandsOffReplaceSource() {
        val partialState = sampleState(loadedFolders = setOf(rootId, summerOutfitId))
        var scanClicks = 0

        composeRule.setContent {
            MaterialTheme {
                InventoryLinkManagerSheetContent(
                    inv = partialState,
                    crawlProgress = InventoryCrawlProgress(isCrawling = false),
                    request = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.BROKEN_LINKS,
                        source = null,
                        initialBrokenScope = BrokenLinkScope.MY_OUTFITS,
                    ),
                    onScanRemainingFolders = { scanClicks++ },
                    onJumpToLink = {},
                    onReplaceLinks = { _, _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDeleteLinks = { _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDismiss = {},
                    scanDispatcher = Dispatchers.Unconfined,
                )
            }
        }

        // Unloaded warning banner with Scan Remaining Folders action must be displayed
        val _ = composeRule.onNodeWithTag("link_manager_unloaded_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("link_manager_scan_remaining")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, scanClicks)
    }

    @Test
    fun brokenLinksTabReplaceSourceSwitchesToReplaceTabWithBrokenSource() {
        val completeState = sampleState()

        composeRule.setContent {
            MaterialTheme {
                InventoryLinkManagerSheetContent(
                    inv = completeState,
                    crawlProgress = InventoryCrawlProgress(isCrawling = false),
                    request = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.BROKEN_LINKS,
                        source = null,
                        initialBrokenScope = BrokenLinkScope.MY_OUTFITS,
                    ),
                    onScanRemainingFolders = {},
                    onJumpToLink = {},
                    onReplaceLinks = { _, _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDeleteLinks = { _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDismiss = {},
                    scanDispatcher = Dispatchers.Unconfined,
                )
            }
        }

        // My Outfits scope shows brokenOutfitLink, not brokenClothingLink
        val _ = composeRule.onNodeWithTag("link_manager_broken_row_${brokenOutfitLink.id}").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("link_manager_scope_all_inventory").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_broken_row_${brokenClothingLink.id}").assertIsDisplayed()

        // Tap Replace Source on brokenOutfitLink -> switches to Replace tab with source populated
        val _ = composeRule.onNodeWithTag("link_manager_replace_source_${brokenOutfitLink.id}").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_source_card").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Purged Dress Link", substring = true).assertIsDisplayed()
    }

    @Test
    fun stateRestorationPreservesRequestTabSelectionsSourceReplacementAndPickerQuery() {
        val state = sampleState()
        val initialRequest = LinkManagerLaunchRequest(
            initialTab = LinkManagerTab.FIND_LINKS,
            source = linkManagerSourceForItem(state, bodyV53),
            initialBrokenScope = BrokenLinkScope.MY_OUTFITS,
        )
        var observedRequest: LinkManagerLaunchRequest? = null
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MaterialTheme {
                var savedRequest by rememberSaveable(stateSaver = LinkManagerLaunchRequestSaver) {
                    mutableStateOf<LinkManagerLaunchRequest?>(initialRequest)
                }
                observedRequest = savedRequest
                savedRequest?.let { req ->
                    InventoryLinkManagerSheetContent(
                        inv = state,
                        crawlProgress = InventoryCrawlProgress(),
                        request = req,
                        onScanRemainingFolders = {},
                        onJumpToLink = {},
                        onReplaceLinks = { _, _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                        onDeleteLinks = { _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                        onDismiss = { savedRequest = null },
                        scanDispatcher = Dispatchers.Unconfined,
                    )
                }
            }
        }

        // 1. Select summerLink in Find Links tab
        val _ = composeRule.onNodeWithTag("link_manager_find_cb_${summerLink.id}").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_find_cb_${summerLink.id}").assertIsOn()

        // 2. Switch to Broken Links tab, switch scope to All Inventory, select brokenClothingLink
        val _ = composeRule.onNodeWithTag("link_manager_tab_broken").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_scope_all_inventory").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_broken_cb_${brokenClothingLink.id}").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_broken_cb_${brokenClothingLink.id}").assertIsOn()

        // 3. Switch to Replace tab, uncheck clubLink, pick bodyV60 replacement, toggle deleteLinksOnly
        val _ = composeRule.onNodeWithTag("link_manager_tab_replace").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_replace_list").performScrollToKey("replace_affected_list")
        val _ = composeRule.onNodeWithTag("link_manager_replace_row_${clubLink.id}").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_replace_row_${clubLink.id}").assertIsOff()
        val _ = composeRule.onNodeWithTag("link_manager_replace_list").performScrollToKey("replace_target_card")
        val _ = composeRule.onNodeWithTag("link_manager_change_replacement").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_picker_item_${bodyV60.id}").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_replace_list").performScrollToKey("replace_delete_only_toggle")
        val _ = composeRule.onNodeWithTag("link_manager_delete_only_row").performClick()

        // 4. Open source picker and enter search query before recreating
        val _ = composeRule.onNodeWithTag("link_manager_replace_list").performScrollToKey("replace_source_card")
        val _ = composeRule.onNodeWithTag("link_manager_change_source").performClick()
        composeRule.onNodeWithTag("link_manager_picker_search").performTextInput("LaraX")

        // Emulate activity recreation / saved instance state restore
        restorationTester.emulateSavedInstanceStateRestore()

        // Request and picker mode + query must survive restoration
        assertEquals(initialRequest, observedRequest)
        val _ = composeRule.onNodeWithTag("link_manager_item_picker_sheet").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("link_manager_picker_search").assertTextContains("LaraX")

        // Dismiss picker and verify Replace tab state survived
        val _ = composeRule.onNodeWithTag("link_manager_picker_close").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_source_card").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(bodyV60.name, substring = true).assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("link_manager_primary_cta")
            .assertIsEnabled()
            .assertTextContains("Delete 1 Link")

        // Verify Find Links selection survived
        val _ = composeRule.onNodeWithTag("link_manager_tab_find").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_find_cb_${summerLink.id}").assertIsOn()

        // Verify Broken Links scope and selection survived
        val _ = composeRule.onNodeWithTag("link_manager_tab_broken").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_broken_cb_${brokenClothingLink.id}").assertIsOn()
    }

    @Test
    fun resultBannerExpandsMultipleLocalizedErrorsAndExceptionFallback() {
        val state = sampleState()
        var throwOnNextDelete = false

        composeRule.setContent {
            MaterialTheme {
                InventoryLinkManagerSheetContent(
                    inv = state,
                    crawlProgress = InventoryCrawlProgress(),
                    request = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.REPLACE,
                        source = linkManagerSourceForItem(state, bodyV53),
                    ),
                    onScanRemainingFolders = {},
                    onJumpToLink = {},
                    onReplaceLinks = { _, _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDeleteLinks = { _, _ ->
                        if (throwOnNextDelete) {
                            throw IllegalStateException("Simulated timeout")
                        }
                        LinkBulkOperationResult(
                            succeededCount = 0,
                            skippedCount = 0,
                            failedCount = 2,
                            cancelled = false,
                            affectedFolderIds = emptySet(),
                            errors = listOf(
                                LinkBulkOperationError(
                                    kind = LinkBulkFailureKind.DELETE_FAILED,
                                    folderId = summerOutfitId,
                                    folderName = "Summer Casual Outfit",
                                ),
                                LinkBulkOperationError(
                                    kind = LinkBulkFailureKind.PARTIAL_DELETE,
                                    folderId = clubOutfitId,
                                    folderName = "Club Neon Outfit",
                                ),
                            ),
                        )
                    },
                    onDismiss = {},
                    scanDispatcher = Dispatchers.Unconfined,
                )
            }
        }

        // Trigger bulk delete returning 2 typed errors
        val _ = composeRule.onNodeWithTag("link_manager_delete_only_row").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_primary_cta").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_confirm_delete_ok").performClick()

        val _ = composeRule.onNodeWithTag("link_manager_result_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("link_manager_result_summary")
            .assertIsDisplayed()
            .assertTextContains("Done: 0 succeeded, 0 skipped, 2 failed.")
        composeRule.onNodeWithTag("link_manager_result_errors_list").assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("link_manager_result_details_toggle")
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .assertTextContains("Show details (2)")
            .performClick()

        val _ = composeRule.onNodeWithTag("link_manager_result_details_toggle")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))

        val _ = composeRule.onNodeWithTag("link_manager_result_errors_list").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("link_manager_result_error_0")
            .assertTextContains("Could not delete link in Summer Casual Outfit.", substring = true)
        val _ = composeRule.onNodeWithTag("link_manager_result_error_1")
            .assertTextContains("Old link in Club Neon Outfit was removed only partially.", substring = true)

        // Now throw an exception on retry and verify localized error fallback + detail
        throwOnNextDelete = true
        val _ = composeRule.onNodeWithTag("link_manager_retry_failed").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_result_details_toggle")
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        val _ = composeRule.onNodeWithTag("link_manager_result_error_0")
            .assertTextContains("Unexpected error while deleting links.", substring = true)
            .assertTextContains("Simulated timeout", substring = true)
    }

    @Test
    fun retryFailedRerunsOnlyRemainingPendingLinks() {
        val invState = mutableStateOf(sampleState())
        val deletedBatches = mutableListOf<List<UUID>>()

        composeRule.setContent {
            MaterialTheme {
                InventoryLinkManagerSheetContent(
                    inv = invState.value,
                    crawlProgress = InventoryCrawlProgress(),
                    request = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.REPLACE,
                        source = linkManagerSourceForItem(invState.value, bodyV53),
                    ),
                    onScanRemainingFolders = {},
                    onJumpToLink = {},
                    onReplaceLinks = { _, _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDeleteLinks = { links, _ ->
                        deletedBatches += links.map { it.id }
                        if (deletedBatches.size == 1) {
                            // First attempt removes summerLink, fails on clubLink
                            val current = invState.value
                            invState.value = current.copy(
                                items = current.items + (summerOutfitId to listOf(brokenOutfitLink)),
                            )
                            LinkBulkOperationResult(
                                succeededCount = 1,
                                skippedCount = 0,
                                failedCount = 1,
                                cancelled = false,
                                affectedFolderIds = setOf(summerOutfitId),
                                errors = listOf(
                                    LinkBulkOperationError(
                                        kind = LinkBulkFailureKind.DELETE_FAILED,
                                        folderId = clubOutfitId,
                                        folderName = "Club Neon Outfit",
                                    ),
                                ),
                            )
                        } else {
                            // Retry removes remaining clubLink
                            val current = invState.value
                            invState.value = current.copy(
                                items = current.items + (clubOutfitId to emptyList()),
                            )
                            LinkBulkOperationResult(
                                succeededCount = links.size,
                                skippedCount = 0,
                                failedCount = 0,
                                cancelled = false,
                                affectedFolderIds = setOf(clubOutfitId),
                            )
                        }
                    },
                    onDismiss = {},
                    scanDispatcher = Dispatchers.Unconfined,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("link_manager_delete_only_row").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_primary_cta").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_confirm_delete_ok").performClick()

        assertEquals(1, deletedBatches.size)
        assertEquals(setOf(summerLink.id, clubLink.id), deletedBatches[0].toSet())

        val _ = composeRule.onNodeWithTag("link_manager_retry_failed")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(2, deletedBatches.size)
        assertEquals(listOf(clubLink.id), deletedBatches[1])
        composeRule.onNodeWithTag("link_manager_retry_failed").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("link_manager_result_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("link_manager_result_summary")
            .assertTextContains("Done: 1 succeeded, 0 skipped, 0 failed.")
    }

    @Test
    fun itemPickerSortsAlphabeticallyBeforeCapAndShowsTruncationNotice() {
        val earlyItem = InventoryItem(
            id = UUID(0x40000000L, 9001L),
            parentId = clothingId,
            name = "AAA_Early_001",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            description = "",
            assetId = null,
        )
        val lateItem = InventoryItem(
            id = UUID(0x40000000L, 9999L),
            parentId = clothingId,
            name = "ZZZ_Late_999",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            description = "",
            assetId = null,
        )
        val bulkItems = buildList {
            for (i in 10..219) {
                add(
                    InventoryItem(
                        id = UUID(0x40000000L, i.toLong()),
                        parentId = clothingId,
                        name = "Item_${i.toString().padStart(3, '0')}",
                        assetType = InventoryActionLogic.ASSET_CLOTHING,
                        invType = 18,
                        description = "",
                        assetId = null,
                    ),
                )
            }
            // Inserted after index 200 to verify sorting happens before capping
            add(earlyItem)
            add(lateItem)
        }
        val base = sampleState()
        val largeState = base.copy(
            items = mapOf(clothingId to bulkItems),
        )

        composeRule.setContent {
            MaterialTheme {
                InventoryLinkManagerSheetContent(
                    inv = largeState,
                    crawlProgress = InventoryCrawlProgress(),
                    request = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.FIND_LINKS,
                        source = null,
                    ),
                    onScanRemainingFolders = {},
                    onJumpToLink = {},
                    onReplaceLinks = { _, _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDeleteLinks = { _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDismiss = {},
                    scanDispatcher = Dispatchers.Unconfined,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("link_manager_find_change_source").performClick()

        // Truncation banner shows 200 of 212 total matches and search refinement hint
        val _ = composeRule.onNodeWithTag("link_manager_picker_cap_notice")
            .assertIsDisplayed()
            .assertTextContains("200", substring = true)
            .assertTextContains("212", substring = true)
            .assertTextContains("Refine your search", substring = true)

        // Alphabetically earliest item (even though inserted past index 200) must be shown
        val _ = composeRule.onNodeWithTag("link_manager_picker_item_${earlyItem.id}").assertIsDisplayed()
        // Alphabetically last item must be truncated past 200
        composeRule.onNodeWithTag("link_manager_picker_item_${lateItem.id}").assertDoesNotExist()

        // Refining search reveals ZZZ_Late_999 and hides the truncation notice
        composeRule.onNodeWithTag("link_manager_picker_search").performTextInput("ZZZ_Late_999")
        val _ = composeRule.onNodeWithTag("link_manager_picker_item_${lateItem.id}").assertIsDisplayed()
        composeRule.onNodeWithTag("link_manager_picker_cap_notice").assertDoesNotExist()
    }

    @Test
    fun capabilitiesForDisablesReplaceLinksForFolderLinksInPersonalAndLibraryInventory() {
        val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
        val libFolderId = UUID.fromString("00000000-0000-4000-8000-000000000105")
        val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

        val personalFolderLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000041"),
            parentId = summerOutfitId,
            name = "Clothing Shortcut",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = clothingId,
        )
        val libraryFolderLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000042"),
            parentId = libFolderId,
            name = "Library Clothing Shortcut",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = libFolderId,
            ownerId = libOwnerId,
        )
        val libraryRegularItem = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000043"),
            parentId = libFolderId,
            name = "Starter Jacket",
            assetType = InventoryActionLogic.ASSET_CLOTHING,
            invType = 18,
            description = "",
            assetId = UUID.fromString("20000000-0000-4000-8000-000000000043"),
            ownerId = libOwnerId,
        )
        val base = sampleState()
        val state = base.copy(
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
            folders = base.folders + mapOf(
                libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
                libFolderId to InventoryFolder(libFolderId, libRootId, "Starter Outfits", 47, 1),
            ),
            items = base.items + mapOf(
                summerOutfitId to (base.items[summerOutfitId].orEmpty() + personalFolderLink),
                libFolderId to listOf(libraryFolderLink, libraryRegularItem),
            ),
        )

        val personalFolderLinkCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(personalFolderLink))
        assertTrue(personalFolderLinkCaps.canFindAllLinks)
        assertFalse(personalFolderLinkCaps.canReplaceLinks)

        val libraryFolderLinkCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(libraryFolderLink))
        assertTrue(libraryFolderLinkCaps.canFindAllLinks)
        assertFalse(libraryFolderLinkCaps.canReplaceLinks)

        val libraryItemCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(libraryRegularItem))
        assertTrue(libraryItemCaps.canFindAllLinks)
        assertTrue(libraryItemCaps.canReplaceLinks)
    }

    @Test
    fun linkManagerSourceForItemResolvesValidAndBrokenFolderLinks() {
        val base = sampleState()
        val validFolderLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000044"),
            parentId = clubOutfitId,
            name = "My Link Alias",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = summerOutfitId,
        )
        val brokenFolderLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000045"),
            parentId = clubOutfitId,
            name = "Missing Folder Alias",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = UUID.fromString("99999999-0000-4000-8000-000000000077"),
        )
        val state = base.copy(
            items = base.items + (clubOutfitId to (base.items[clubOutfitId].orEmpty() + listOf(validFolderLink, brokenFolderLink))),
        )

        val validSource = linkManagerSourceForItem(state, validFolderLink)
        val directFolderSource = linkManagerSourceForFolder(state, summerOutfitId)
        assertEquals(directFolderSource, validSource)
        assertEquals("Summer Casual Outfit", validSource.displayName)
        assertEquals("My Outfits", validSource.folderBreadcrumb)
        assertTrue(validSource.isFolder)
        assertFalse(validSource.isBrokenSource)

        val brokenSource = linkManagerSourceForItem(state, brokenFolderLink)
        assertEquals("Missing Folder Alias", brokenSource.displayName)
        assertEquals("My Outfits / Club Neon Outfit", brokenSource.folderBreadcrumb)
        assertTrue(brokenSource.isFolder)
        assertTrue(brokenSource.isBrokenSource)
    }

    @Test
    fun switchingFromFindLinksOnFolderLinkToReplaceBlocksItemReplaceAndAllowsDeleteOnly() {
        val base = sampleState()
        val folderLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000046"),
            parentId = clubOutfitId,
            name = "Outfit Alias",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = summerOutfitId,
        )
        val state = base.copy(
            items = base.items + (clubOutfitId to (base.items[clubOutfitId].orEmpty() + folderLink)),
        )
        var replaceInvocations = 0
        val deletedBatches = mutableListOf<List<UUID>>()

        composeRule.setContent {
            MaterialTheme {
                InventoryLinkManagerSheetContent(
                    inv = state,
                    crawlProgress = InventoryCrawlProgress(),
                    request = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.FIND_LINKS,
                        source = linkManagerSourceForItem(state, folderLink),
                    ),
                    onScanRemainingFolders = {},
                    onJumpToLink = {},
                    onReplaceLinks = { _, _, _ ->
                        replaceInvocations++
                        LinkBulkOperationResult(0, 0, 0, false, emptySet())
                    },
                    onDeleteLinks = { links, _ ->
                        deletedBatches += links.map { it.id }
                        LinkBulkOperationResult(
                            succeededCount = links.size,
                            skippedCount = 0,
                            failedCount = 0,
                            cancelled = false,
                            affectedFolderIds = setOf(clubOutfitId),
                        )
                    },
                    onDismiss = {},
                    scanDispatcher = Dispatchers.Unconfined,
                )
            }
        }

        // Switch from Find Links to Replace with the resolved folder source active
        val _ = composeRule.onNodeWithTag("link_manager_tab_replace").performClick()

        // Source card shows the resolved target folder name and parent breadcrumb
        val _ = composeRule.onNodeWithTag("link_manager_source_card").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Summer Casual Outfit", substring = true).assertIsDisplayed()
        val _ = composeRule.onNodeWithText("My Outfits", substring = true).assertIsDisplayed()

        // Replacement picker and Replace CTA are disabled while deleteLinksOnly is false
        val _ = composeRule.onNodeWithTag("link_manager_change_replacement").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("link_manager_primary_cta").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("link_manager_folder_replace_note")
            .assertIsDisplayed()
            .assertTextContains("Folder links can be deleted", substring = true)

        // Enabling Delete links only enables bulk deletion after confirmation
        val _ = composeRule.onNodeWithTag("link_manager_replace_list").performScrollToKey("replace_delete_only_toggle")
        val _ = composeRule.onNodeWithTag("link_manager_delete_only_row").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_primary_cta")
            .assertIsEnabled()
            .assertTextContains("Delete 1 Link")
            .performClick()

        val _ = composeRule.onNodeWithTag("link_manager_confirm_delete_ok").assertIsDisplayed().performClick()

        assertEquals(0, replaceInvocations)
        assertEquals(listOf(listOf(folderLink.id)), deletedBatches)
    }

    @Test
    fun sourcePickerFiltersFolderLinksOnReplaceTabWhenDeleteOnlyOffButAllowsOnFindLinks() {
        val base = sampleState()
        val folderLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000047"),
            parentId = clubOutfitId,
            name = "AA_FolderLink_PickTest",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = summerOutfitId,
        )
        val state = base.copy(
            items = base.items + (clubOutfitId to (base.items[clubOutfitId].orEmpty() + folderLink)),
        )

        composeRule.setContent {
            MaterialTheme {
                InventoryLinkManagerSheetContent(
                    inv = state,
                    crawlProgress = InventoryCrawlProgress(),
                    request = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.FIND_LINKS,
                        source = null,
                    ),
                    onScanRemainingFolders = {},
                    onJumpToLink = {},
                    onReplaceLinks = { _, _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDeleteLinks = { _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDismiss = {},
                    scanDispatcher = Dispatchers.Unconfined,
                )
            }
        }

        // Find Links source picker allows folder links
        val _ = composeRule.onNodeWithTag("link_manager_find_change_source").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_picker_item_${folderLink.id}").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("link_manager_picker_close").performClick()

        // Replace tab source picker hides folder links while deleteLinksOnly is false
        val _ = composeRule.onNodeWithTag("link_manager_tab_replace").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_change_source").performClick()
        composeRule.onNodeWithTag("link_manager_picker_item_${folderLink.id}").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("link_manager_picker_item_${bodyV53.id}").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("link_manager_picker_close").performClick()

        // Enabling Delete links only allows picking folder links in Replace tab source picker
        val _ = composeRule.onNodeWithTag("link_manager_delete_only_row").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_change_source").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_picker_item_${folderLink.id}").assertIsDisplayed()
    }

    @Test
    fun computeRetryableLinksExcludesFolderLinksFromReplaceButKeepsForDelete() {
        val base = sampleState()
        val folderLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000048"),
            parentId = clubOutfitId,
            name = "Clothing Folder Link",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = clothingId,
        )
        val state = base.copy(
            items = base.items + (clubOutfitId to (base.items[clubOutfitId].orEmpty() + folderLink)),
        )

        val (replaceRetryLinks, replaceTarget) = computeRetryableLinks(
            inv = state,
            attempt = LinkBulkAttempt(
                mode = LinkBulkAttemptMode.REPLACE,
                linkIds = listOf(summerLink.id, folderLink.id),
                replacementTargetId = bodyV60.id,
            ),
        )
        assertEquals(bodyV60.id, replaceTarget?.id)
        assertEquals(listOf(summerLink.id), replaceRetryLinks.map { it.id })

        val (deleteRetryLinks, deleteTarget) = computeRetryableLinks(
            inv = state,
            attempt = LinkBulkAttempt(
                mode = LinkBulkAttemptMode.DELETE,
                linkIds = listOf(summerLink.id, folderLink.id),
                replacementTargetId = null,
            ),
        )
        assertEquals(null, deleteTarget)
        assertEquals(listOf(summerLink.id, folderLink.id), deleteRetryLinks.map { it.id })
    }

    @Test
    fun findAndBrokenCheckboxesExposeLocalizedEntityLabelsAndDisabledState() {
        val state = sampleState()

        composeRule.setContent {
            MaterialTheme {
                InventoryLinkManagerSheetContent(
                    inv = state,
                    crawlProgress = InventoryCrawlProgress(),
                    request = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.FIND_LINKS,
                        source = linkManagerSourceForItem(state, bodyV53),
                    ),
                    onScanRemainingFolders = {},
                    onJumpToLink = {},
                    onReplaceLinks = { _, _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDeleteLinks = { _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDismiss = {},
                    scanDispatcher = Dispatchers.Unconfined,
                )
            }
        }

        // FindLinkRow checkboxes have entity-qualified accessible names and preserve disabled COF state
        val _ = composeRule.onNodeWithTag("link_manager_find_cb_${summerLink.id}")
            .assertContentDescriptionEquals("Select, ${summerLink.name}")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsEnabled()
            .assertIsOff()
        val _ = composeRule.onNodeWithTag("link_manager_find_cb_${cofLink.id}")
            .assertContentDescriptionEquals("Select, ${cofLink.name}")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsNotEnabled()

        // Switch to Broken Links tab and verify BrokenLinkRow checkbox accessible name
        val _ = composeRule.onNodeWithTag("link_manager_tab_broken").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_broken_cb_${brokenOutfitLink.id}")
            .assertContentDescriptionEquals("Select, ${brokenOutfitLink.name}")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assertIsEnabled()
            .assertIsOff()
    }

    @Test
    fun replaceAffectedRowExposesSingleToggleableWithoutDuplicateChildCheckbox() {
        val state = sampleState()

        composeRule.setContent {
            MaterialTheme {
                InventoryLinkManagerSheetContent(
                    inv = state,
                    crawlProgress = InventoryCrawlProgress(),
                    request = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.REPLACE,
                        source = linkManagerSourceForItem(state, bodyV53),
                    ),
                    onScanRemainingFolders = {},
                    onJumpToLink = {},
                    onReplaceLinks = { _, _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDeleteLinks = { _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDismiss = {},
                    scanDispatcher = Dispatchers.Unconfined,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("link_manager_replace_list").performScrollToKey("replace_affected_list")

        val rowNode = composeRule.onNodeWithTag("link_manager_replace_row_${summerLink.id}")
        val _ = rowNode
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
            .assertHeightIsAtLeast(48.dp)

        // Decorative child indicator must not expose its own ToggleableState or click action
        val indicatorSemantics = composeRule.onNodeWithTag(
            "link_manager_replace_cb_${summerLink.id}",
            useUnmergedTree = true,
        ).fetchSemanticsNode()
        assertEquals(null, indicatorSemantics.config.getOrNull(SemanticsProperties.ToggleableState))
        assertEquals(null, indicatorSemantics.config.getOrNull(SemanticsActions.OnClick))

        val _ = rowNode.performClick()
        val _ = rowNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))
    }

    @Test
    fun tabsScopeChipsAndSectionHeadersExposeGroupAndHeadingSemantics() {
        val state = sampleState()

        composeRule.setContent {
            MaterialTheme {
                InventoryLinkManagerSheetContent(
                    inv = state,
                    crawlProgress = InventoryCrawlProgress(),
                    request = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.REPLACE,
                        source = linkManagerSourceForItem(state, bodyV53),
                    ),
                    onScanRemainingFolders = {},
                    onJumpToLink = {},
                    onReplaceLinks = { _, _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDeleteLinks = { _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDismiss = {},
                    scanDispatcher = Dispatchers.Unconfined,
                )
            }
        }

        // Segmented tabs row exposes SelectableGroup
        val findTabNode = composeRule.onNodeWithTag("link_manager_tab_find").fetchSemanticsNode()
        assertTrue(
            "LinkManagerSegmentedTabs container must expose SelectableGroup",
            findTabNode.parent?.config?.contains(SemanticsProperties.SelectableGroup) == true,
        )

        // Affected outfits & folders header exposes Heading
        val _ = composeRule.onNodeWithTag("link_manager_replace_list").performScrollToKey("replace_affected_header")
        val _ = composeRule.onNodeWithText("Affected outfits & folders (2)")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        // Switch to Broken Links tab: scope chip row exposes SelectableGroup and folder header exposes Heading
        val _ = composeRule.onNodeWithTag("link_manager_tab_broken").performClick()
        val myOutfitsChipNode = composeRule.onNodeWithTag("link_manager_scope_my_outfits").fetchSemanticsNode()
        assertTrue(
            "Broken links scope chip row must expose SelectableGroup",
            myOutfitsChipNode.parent?.config?.contains(SemanticsProperties.SelectableGroup) == true,
        )
        val _ = composeRule.onNodeWithText("My Outfits / Summer Casual Outfit")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
    }

    @Test
    fun resultBannerSeparatesButtonsAndUsesAssertiveForErrorsOrCancellationAndPoliteForSuccess() {
        val state = sampleState()
        var nextResult = LinkBulkOperationResult(
            succeededCount = 2,
            skippedCount = 0,
            failedCount = 0,
            cancelled = false,
            affectedFolderIds = setOf(summerOutfitId, clubOutfitId),
        )

        composeRule.setContent {
            MaterialTheme {
                InventoryLinkManagerSheetContent(
                    inv = state,
                    crawlProgress = InventoryCrawlProgress(),
                    request = LinkManagerLaunchRequest(
                        initialTab = LinkManagerTab.REPLACE,
                        source = linkManagerSourceForItem(state, bodyV53),
                    ),
                    onScanRemainingFolders = {},
                    onJumpToLink = {},
                    onReplaceLinks = { _, _, _ -> LinkBulkOperationResult(0, 0, 0, false, emptySet()) },
                    onDeleteLinks = { _, _ -> nextResult },
                    onDismiss = {},
                    scanDispatcher = Dispatchers.Unconfined,
                )
            }
        }

        // 1. Success result -> polite live region on summary, no live region on outer banner container
        val _ = composeRule.onNodeWithTag("link_manager_delete_only_row").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_primary_cta").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_confirm_delete_ok").performClick()

        val successBannerNode = composeRule.onNodeWithTag("link_manager_result_banner").fetchSemanticsNode()
        assertEquals(null, successBannerNode.config.getOrNull(SemanticsProperties.LiveRegion))
        val _ = composeRule.onNodeWithTag("link_manager_result_summary")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assertTextContains("Done: 2 succeeded, 0 skipped, 0 failed.")

        // 2. Error result -> assertive live region on summary; details toggle & retry remain independent buttons
        nextResult = LinkBulkOperationResult(
            succeededCount = 1,
            skippedCount = 0,
            failedCount = 1,
            cancelled = false,
            affectedFolderIds = setOf(summerOutfitId),
            errors = listOf(
                LinkBulkOperationError(
                    kind = LinkBulkFailureKind.DELETE_FAILED,
                    folderId = clubOutfitId,
                    folderName = "Club Neon Outfit",
                ),
            ),
        )
        val _ = composeRule.onNodeWithTag("link_manager_primary_cta").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_confirm_delete_ok").performClick()

        val errorBannerNode = composeRule.onNodeWithTag("link_manager_result_banner").fetchSemanticsNode()
        assertEquals(null, errorBannerNode.config.getOrNull(SemanticsProperties.LiveRegion))
        val _ = composeRule.onNodeWithTag("link_manager_result_summary")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
            .assertTextContains("Done: 1 succeeded, 0 skipped, 1 failed.")

        val detailsToggle = composeRule.onNodeWithTag("link_manager_result_details_toggle")
        val _ = detailsToggle
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))
            .performClick()
        val _ = detailsToggle
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))

        val _ = composeRule.onNodeWithTag("link_manager_retry_failed")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick))

        // 3. Cancelled result with zero failed items -> still uses assertive live region
        nextResult = LinkBulkOperationResult(
            succeededCount = 1,
            skippedCount = 0,
            failedCount = 0,
            cancelled = true,
            affectedFolderIds = setOf(summerOutfitId),
        )
        val _ = composeRule.onNodeWithTag("link_manager_retry_failed").performClick()
        val _ = composeRule.onNodeWithTag("link_manager_result_summary")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
            .assertTextContains("Cancelled: 1 succeeded, 0 skipped, 0 failed.")
    }
}
