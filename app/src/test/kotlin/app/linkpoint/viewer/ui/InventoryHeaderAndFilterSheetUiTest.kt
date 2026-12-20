package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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

        // Header shows folder title, Multi-select, Layout toggle, direct New Folder, and overflow menu.
        composeRule.onNodeWithTag("inventory_multi_select_toggle")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("inventory_layout_mode_toggle")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("inventory_toolbar_new_folder")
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

    @Test
    fun layoutModeToggleSwitchesBetweenListAndGridAndPersistsAcrossReopen() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.prefs.inventoryLayoutMode = InventoryLayoutMode.LIST.prefValue
        setSessionInventory(host.session, sampleState())
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")

        var compositionKey by mutableIntStateOf(0)
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                key(compositionKey) {
                    InventoryScreen(host = host)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_content_list").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_content_grid").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_layout_mode_toggle")
            .assertContentDescriptionEquals("Switch to grid view")
            .performClick()
        composeRule.waitForIdle()

        assertEquals(InventoryLayoutMode.GRID.prefValue, host.prefs.inventoryLayoutMode)
        composeRule.onNodeWithTag("inventory_content_grid").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_content_list").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_layout_mode_toggle")
            .assertContentDescriptionEquals("Switch to list view")
        composeRule.onNodeWithTag("inventory_grid_folder_$folderId").assertIsDisplayed()

        // Re-open InventoryScreen from scratch and confirm saved GRID preference is restored.
        composeRule.runOnIdle { compositionKey++ }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_content_grid").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_content_list").assertDoesNotExist()

        // Toggle back to LIST and confirm persistence.
        composeRule.onNodeWithTag("inventory_layout_mode_toggle").performClick()
        composeRule.waitForIdle()
        assertEquals(InventoryLayoutMode.LIST.prefValue, host.prefs.inventoryLayoutMode)
        composeRule.onNodeWithTag("inventory_content_list").assertIsDisplayed()
    }

    @Test
    fun gridModeSupportsFolderNavigationAndMultiSelect() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.prefs.inventoryLayoutMode = InventoryLayoutMode.GRID.prefValue
        setSessionInventory(host.session, sampleState())
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // Tap folder card in grid mode to navigate into subfolder.
        composeRule.onNodeWithTag("inventory_grid_folder_$folderId").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_grid_item_${clothingItem.id}").assertIsDisplayed()

        // Enter multi-select and toggle item card selection.
        composeRule.onNodeWithTag("inventory_multi_select_toggle").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_multi_select_toolbar").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_grid_item_${clothingItem.id}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_bulk_action_bar").assertIsDisplayed()
    }

    @Test
    fun quickRecentsStripTapsWithoutLeavingFolderCollapsesAndHidesOnOtherTabs() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.prefs.inventoryLayoutMode = InventoryLayoutMode.LIST.prefValue
        host.prefs.inventoryRecentsStripCollapsed = false
        val nowSec = (System.currentTimeMillis() / 1000L).toInt()
        val recentClothingItem = clothingItem.copy(creationDate = nowSec - 60)
        val recentState = sampleState().copy(
            items = linkedMapOf(
                folderId to listOf(recentClothingItem, scriptItem),
                trashId to listOf(trashedScriptItem),
            ),
        )
        setSessionInventory(host.session, recentState)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // Strip is visible on ALL tab with non-empty recent items.
        composeRule.onNodeWithTag("inventory_quick_recents_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_quick_recents_row").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_quick_recent_tile_${clothingItem.id}")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(62.dp)

        // Navigate into subfolder, tap a recent tile, verify primary tap runs without leaving folder.
        composeRule.onNodeWithText("My Favorite Outfits").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_quick_recent_tile_${clothingItem.id}").performClick()
        composeRule.waitForIdle()
        // Clothing primary tap opens the item action sheet while keeping the current folder context.
        assertTrue(composeRule.onAllNodesWithText("My Favorite Outfits").fetchSemanticsNodes().isNotEmpty())

        // Collapse and expand the strip and verify preference persistence.
        composeRule.onNodeWithTag("inventory_quick_recents_toggle").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue(host.prefs.inventoryRecentsStripCollapsed)
        composeRule.onNodeWithTag("inventory_quick_recents_row").assertDoesNotExist()

        composeRule.onNodeWithTag("inventory_quick_recents_toggle").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertFalse(host.prefs.inventoryRecentsStripCollapsed)
        composeRule.onNodeWithTag("inventory_quick_recents_row").assertIsDisplayed()

        // Strip is hidden on RECENT, WORN, INBOX, and LIBRARY tabs.
        for (subView in listOf("recent", "worn", "inbox", "library")) {
            composeRule.runOnIdle {
                host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, subView)
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag("inventory_quick_recents_strip").assertDoesNotExist()
        }
    }

    @Test
    fun directToolbarNewFolderOpensDialogDirectlyAndHidesInReadOnlyContexts() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.prefs.inventoryLayoutMode = InventoryLayoutMode.LIST.prefValue
        setSessionInventory(host.session, sampleState())
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // Tap direct New Folder toolbar button -> opens New Folder dialog directly without create sheet.
        composeRule.onNodeWithTag("inventory_toolbar_new_folder")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_create_menu_sheet").assertDoesNotExist()
        composeRule.onNodeWithText("New Folder").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.waitForIdle()

        // Navigate to Trash -> direct New Folder button is hidden.
        composeRule.onNodeWithText("Trash").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_toolbar_new_folder").assertDoesNotExist()

        // Switch to Library -> direct New Folder button is hidden.
        composeRule.runOnIdle {
            host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "library")
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_toolbar_new_folder").assertDoesNotExist()
    }
}
