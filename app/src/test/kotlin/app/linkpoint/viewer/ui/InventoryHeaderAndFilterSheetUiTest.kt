package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp", application = TestLinkpointApp::class)
class InventoryHeaderAndFilterSheetUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val folderId = UUID.fromString("00000000-0000-4000-8000-000000000010")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")

    private val clothingItem = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000001"),
        parentId = folderId,
        name = "Summer Jacket",
        assetType = InventoryActionLogic.ASSET_CLOTHING,
        invType = 5,
        description = "",
        assetId = null,
        ownerMask = InventoryItem.PERM_COPY or InventoryItem.PERM_MODIFY,
    )
    private val scriptItem = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000002"),
        parentId = folderId,
        name = "Door Controller Script",
        assetType = InventoryActionLogic.ASSET_SCRIPT,
        invType = 10,
        description = "",
        assetId = null,
        ownerMask = InventoryItem.PERM_COPY,
    )
    private val trashedScriptItem = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000003"),
        parentId = trashId,
        name = "Deleted Utility Script",
        assetType = InventoryActionLogic.ASSET_SCRIPT,
        invType = 10,
        description = "",
        assetId = null,
        ownerMask = InventoryItem.PERM_COPY,
    )

    private fun sampleState(): InventoryState = InventoryState(
        rootId = rootId,
        folders = linkedMapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            folderId to InventoryFolder(folderId, rootId, "My Favorite Outfits", -1, 1),
            trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
        ),
        items = linkedMapOf(
            folderId to listOf(clothingItem, scriptItem),
            trashId to listOf(trashedScriptItem),
        ),
        loaded = setOf(rootId, folderId, trashId),
    )

    @Suppress("UNCHECKED_CAST")
    private fun setSessionInventory(session: ViewerSession, state: InventoryState) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }
        (field.get(session) as MutableStateFlow<InventoryState>).value = state
    }

    @Test
    fun portraitPersonalSubfolderConsolidatesHeaderActionsIntoOverflowMenuAndSingleUtilityRow() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleState())
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // Navigate into subfolder
        composeRule.onNodeWithText("My Favorite Outfits").performClick()
        composeRule.waitForIdle()

        // Header shows folder title, Multi-select, and overflow menu; creation controls are not inline.
        composeRule.onNodeWithTag("inventory_multi_select_toggle")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("inventory_folder_actions_menu")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("inventory_new_folder").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_new_notecard").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_upload_asset").assertDoesNotExist()

        // Single utility row outside Recent shows Sort and Filters, no flat 15-chip strip.
        composeRule.onNodeWithTag("inventory_utility_row").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sort_toggle").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("inventory_filters_button").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("inventory_filters_badge").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_filters_clear").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_filter_chips").assertDoesNotExist()

        // Opening overflow menu reveals labeled creation actions and Refresh.
        composeRule.onNodeWithTag("inventory_folder_actions_menu").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_new_folder").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_new_notecard").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_upload_asset").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_refresh").assertIsDisplayed()
    }

    @Test
    fun filterSheetUpdatesBadgeLiveResultsAndResetsCleanly() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleState())
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // Open grouped filter sheet.
        composeRule.onNodeWithTag("inventory_filters_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_filter_sheet").assertIsDisplayed()
        composeRule.onNodeWithText("Category (single select)").assertIsDisplayed()
        composeRule.onNodeWithText("More types (multi-select)").assertIsDisplayed()
        composeRule.onNodeWithText("Selecting an extra type clears the category filter.").assertIsDisplayed()

        // Select Category: Clothing -> 1 active filter.
        composeRule.onNodeWithTag("inventory_filter_clothing").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_filter_clothing").assertIsSelected()

        // Toggle extra type: Script -> clears Clothing category, still 1 active filter.
        composeRule.onNodeWithTag("inventory_type_chip_script").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_type_chip_script").assertIsSelected()
        composeRule.onNodeWithTag("inventory_filter_clothing").performScrollTo().assertIsNotSelected()

        // Scroll to lower sections and verify Permissions + Scope headings and toggles -> 3 active filters.
        composeRule.onNodeWithText("Permissions (multi-select)").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_perm_copyable").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Scope").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_filter_include_trash").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Dismiss sheet -> badge shows 3, Clear chip visible, both scripts (including Trash) appear.
        composeRule.onNodeWithTag("inventory_filter_sheet_done").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_filters_badge").assertIsDisplayed()
        composeRule.onNodeWithText("3").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_filters_clear").assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodes(hasTestTag("inventory_filters_badge")).fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodes(hasText("Deleted Utility Script")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("Door Controller Script").assertIsDisplayed()
        composeRule.onNodeWithText("Deleted Utility Script").assertIsDisplayed()
        composeRule.onNodeWithText("Summer Jacket").assertDoesNotExist()

        // Re-open sheet and tap Reset -> clears all filters; Done closes sheet with no badge.
        composeRule.onNodeWithTag("inventory_filters_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_filter_sheet_reset").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_filter_sheet_done").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_filters_badge").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_filters_clear").assertDoesNotExist()

        // Re-apply a filter and verify one-tap Clear in the utility row also removes it.
        composeRule.onNodeWithTag("inventory_filters_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_filter_clothing").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("inventory_filter_sheet_done").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_filters_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_filters_clear").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_filters_badge").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_filters_clear").assertDoesNotExist()
    }

    @Test
    fun recentTabRendersTimeWindowsInlineWithSortAndFilters() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleState())
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "recent")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_utility_row").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_recent_window_last_7d").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sort_toggle").assertExists()
        composeRule.onNodeWithTag("inventory_filters_button").assertExists()
    }
}
