package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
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
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class InventoryLibraryUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val objectsId = UUID.fromString("00000000-0000-4000-8000-000000000002")
    private val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
    private val libClothingId = UUID.fromString("00000000-0000-4000-8000-000000000105")
    private val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

    private val personalItem = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000001"),
        parentId = objectsId,
        name = "Personal Box",
        assetType = 6,
        invType = 6,
        description = "",
        assetId = null,
    )
    private val libraryItem = InventoryItem(
        id = UUID.fromString("20000000-0000-4000-8000-000000000001"),
        parentId = libClothingId,
        name = "Starter Outfit Jacket",
        assetType = 5,
        invType = 5,
        description = "",
        assetId = null,
        ownerId = libOwnerId,
    )

    private fun sampleState(withLibrary: Boolean = true): InventoryState {
        val baseFolders = linkedMapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            objectsId to InventoryFolder(objectsId, rootId, "My Builds", 6, 1),
        )
        val baseItems = linkedMapOf(
            objectsId to listOf(personalItem),
        )
        val loaded = linkedSetOf(rootId, objectsId)
        if (withLibrary) {
            baseFolders[libRootId] = InventoryFolder(libRootId, null, "Library", 8, 1)
            baseFolders[libClothingId] = InventoryFolder(libClothingId, libRootId, "Starter Outfits", 5, 1)
            baseItems[libClothingId] = listOf(libraryItem)
            loaded += libRootId
            loaded += libClothingId
        }
        return InventoryState(
            rootId = rootId,
            libraryRootId = if (withLibrary) libRootId else null,
            libraryOwnerId = if (withLibrary) libOwnerId else null,
            folders = baseFolders,
            items = baseItems,
            loaded = loaded,
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun setSessionInventory(session: ViewerSession, state: InventoryState) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory").apply { isAccessible = true }
        (field.get(session) as MutableStateFlow<InventoryState>).value = state
    }

    @Test
    fun capabilitiesForMarksLibraryFoldersAndItemsReadOnlyWhileAllowingItemCopy() {
        val state = sampleState(withLibrary = true)
        val libFolder = requireNotNull(state.folders[libClothingId])
        val folderCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Folder(libFolder))
        assertTrue(folderCaps.isProtectedSystemFolder)
        assertFalse(folderCaps.canCreateSubfolder)
        assertFalse(folderCaps.canRename)
        assertFalse(folderCaps.canMove)
        assertFalse(folderCaps.canCopy)
        assertFalse(folderCaps.canMoveToTrash)
        assertFalse(folderCaps.canDeletePermanentlyWithConfirm)
        assertFalse(folderCaps.canShare)
        assertTrue(InventoryActionLogic.isProtectedForBulkDelete(state, libFolder))

        val itemCaps = InventoryActionLogic.capabilitiesFor(state, InventoryTarget.Item(libraryItem))
        assertFalse(itemCaps.canCreateSubfolder)
        assertFalse(itemCaps.canRename)
        assertFalse(itemCaps.canMove)
        assertTrue(itemCaps.canCopy)
        assertFalse(itemCaps.canCreateLink)
        assertFalse(itemCaps.canMoveToTrash)
        assertFalse(itemCaps.canDeletePermanentlyWithConfirm)
        assertFalse(itemCaps.canShare)
        assertTrue(itemCaps.canViewProperties)
        assertTrue(itemCaps.canUseItemActions)

        val bulk = InventoryActionLogic.bulkCapabilitiesFor(state, listOf(InventoryTarget.Item(libraryItem)))
        assertTrue(bulk.hasProtectedSelection)
        assertFalse(bulk.canMove)
        assertFalse(bulk.canMoveToTrash)
        assertFalse(bulk.canDeletePermanently)
        assertFalse(bulk.canShare)
    }

    @Test
    fun resolveVisibleEntriesAndNavigationReconciliationHandleLibraryTab() {
        val state = sampleState(withLibrary = true)
        val filter = InventoryFilterState(tab = InventoryTab.LIBRARY)

        val rootEntries = InventoryActionLogic.resolveVisibleEntries(state, libRootId, "", filter)
        assertEquals(listOf(libClothingId), rootEntries.folders.map { it.id })
        assertTrue(rootEntries.items.isEmpty())

        val subEntries = InventoryActionLogic.resolveVisibleEntries(state, libClothingId, "", filter)
        assertEquals(listOf(libraryItem), subEntries.items)

        val searchEntries = InventoryActionLogic.resolveVisibleEntries(state, libRootId, "Starter", filter)
        assertEquals(listOf(libraryItem), searchEntries.items)
        assertFalse(searchEntries.items.any { it.id == personalItem.id })

        assertEquals(
            listOf(libClothingId),
            InventoryActionLogic.reconcileNavigationPath(state, listOf(libClothingId), rootId = state.libraryRootId),
        )

        val noLibState = sampleState(withLibrary = false)
        val emptyLib = InventoryActionLogic.resolveVisibleEntries(noLibState, rootId, "", filter)
        assertTrue(emptyLib.folders.isEmpty())
        assertTrue(emptyLib.items.isEmpty())
        assertTrue(InventoryActionLogic.reconcileNavigationPath(noLibState, listOf(libClothingId), rootId = noLibState.libraryRootId).isEmpty())
    }

    @Test
    fun inventoryScreenLibraryTabBrowsesSubfoldersHidesWriteControlsAndOffersCopyToMyInventory() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleState(withLibrary = true))
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "library")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // Write controls, create menu, folder actions overflow menu, and multi-select must be hidden in Library,
        // while Refresh and Filters remain directly accessible.
        composeRule.onNodeWithTag("inventory_create_menu").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_new_folder").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_upload_asset").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_new_notecard").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_multi_select_toggle").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_folder_actions_menu").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_refresh").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_filters_button").assertIsDisplayed()

        // Library subfolder is visible; personal folder is not.
        composeRule.onNodeWithText("Starter Outfits").assertIsDisplayed()
        composeRule.onNodeWithText("My Builds").assertDoesNotExist()

        // Open Library subfolder -> item appears with breadcrumbs and folder Replace/Add outfit chips.
        composeRule.onNodeWithText("Starter Outfits").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_breadcrumb_$libRootId").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_breadcrumb_$libClothingId").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_wear_current_folder").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_add_current_folder").assertIsDisplayed()
        composeRule.onNodeWithText("Starter Outfit Jacket").assertIsDisplayed()

        // Open item action sheet -> Wear/Add Layer and Copy to My Inventory are shown; write controls are absent.
        composeRule.onNodeWithText("Starter Outfit Jacket").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_sheet_wear_item").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sheet_add_layer").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sheet_copy_item").assertIsDisplayed()
        composeRule.onNodeWithText("Copy to My Inventory…").assertIsDisplayed()
        composeRule.onNodeWithText("Rename").assertDoesNotExist()
        composeRule.onNodeWithText("Move to Folder…").assertDoesNotExist()
        composeRule.onNodeWithText("Move to Trash").assertDoesNotExist()
    }

    @Test
    fun inventoryScreenShowsEmptyStateWhenLibraryAbsentAndKeepsPersonalInventoryFunctional() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleState(withLibrary = false))
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "library")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("This grid did not provide a Library.").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_create_menu").assertDoesNotExist()

        // Switching back to personal inventory restores the folder actions overflow menu with creation actions and refresh.
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("My Builds").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_create_menu").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_folder_actions_menu").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_new_folder").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_new_notecard").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_upload_asset").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_refresh").assertIsDisplayed()
    }

    @Test
    fun inventoryScreenLibrarySearchShowsUnloadedBannerUntilLibrarySubfoldersLoad() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val baseState = sampleState(withLibrary = true)
        val unloadedState = baseState.copy(loaded = setOf(rootId, objectsId, libRootId))
        setSessionInventory(host.session, unloadedState)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "library")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        // In browse mode, the unloaded-folders search banner stays hidden.
        composeRule.onNodeWithTag("inventory_unloaded_refresh").assertDoesNotExist()

        // Typing a search query on the Library tab surfaces the unloaded-folders banner and Refresh button.
        composeRule.onNodeWithTag("inventory_search_input").performTextInput("Starter")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodes(androidx.compose.ui.test.hasTestTag("inventory_unloaded_refresh"))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("inventory_unloaded_refresh").assertIsDisplayed()

        // Once all Library folders are loaded, the banner disappears.
        setSessionInventory(host.session, baseState)
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodes(androidx.compose.ui.test.hasTestTag("inventory_unloaded_refresh"))
                .fetchSemanticsNodes()
                .isEmpty()
        }
        composeRule.onNodeWithTag("inventory_unloaded_refresh").assertDoesNotExist()
    }

    @Test
    fun linkedLibraryFolderActionSheetShowsOutfitActions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val baseState = sampleState(withLibrary = true)
        val libraryFolderLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000001"),
            parentId = objectsId,
            name = "Starter Outfits Link",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = libClothingId,
        )
        val state = baseState.copy(
            items = baseState.items + (objectsId to (baseState.items[objectsId].orEmpty() + libraryFolderLink)),
        )
        setSessionInventory(host.session, state)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("My Builds").performClick()
        composeRule.waitForIdle()

        val actionLabel = AccessibleControlsDefaults.formatEntityActionLabel(
            app.getString(R.string.social_info_item_actions),
            libraryFolderLink.name,
        )
        composeRule.onNodeWithContentDescription(actionLabel).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_sheet_wear_folder").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sheet_add_folder").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sheet_remove_folder").assertIsDisplayed()
    }

    @Test
    fun linkedFolderActionSheetHidesOutfitActionsWhenTargetingCurrentOutfit() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val baseState = sampleState(withLibrary = true)
        val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")
        val cofLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000003"),
            parentId = objectsId,
            name = "Current Outfit Link",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = cofId,
        )
        val state = baseState.copy(
            folders = baseState.folders + (cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1)),
            items = baseState.items + (objectsId to (baseState.items[objectsId].orEmpty() + cofLink)),
            loaded = baseState.loaded + cofId,
        )
        setSessionInventory(host.session, state)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("My Builds").performClick()
        composeRule.waitForIdle()

        val cofActionLabel = AccessibleControlsDefaults.formatEntityActionLabel(
            app.getString(R.string.social_info_item_actions),
            cofLink.name,
        )
        composeRule.onNodeWithContentDescription(cofActionLabel).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_sheet_wear_folder").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_sheet_add_folder").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_sheet_remove_folder").assertDoesNotExist()
    }

    @Test
    fun linkedLibraryFolderActionSheetHidesOutfitActionsWhenLinkIsInTrash() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val baseState = sampleState(withLibrary = true)
        val trashId = UUID.fromString("00000000-0000-4000-8000-00000000000e")
        val trashedLibraryLink = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000002"),
            parentId = trashId,
            name = "Trashed Starter Outfits Link",
            assetType = InventoryActionLogic.ASSET_LINK_FOLDER,
            invType = 8,
            description = "",
            assetId = libClothingId,
        )
        val state = baseState.copy(
            folders = baseState.folders + (trashId to InventoryFolder(trashId, rootId, "Trash", InventoryActionLogic.FOLDER_TYPE_TRASH, 1)),
            items = baseState.items + (trashId to listOf(trashedLibraryLink)),
            loaded = baseState.loaded + trashId,
        )
        setSessionInventory(host.session, state)
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "all")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Trash").performClick()
        composeRule.waitForIdle()

        val trashedActionLabel = AccessibleControlsDefaults.formatEntityActionLabel(
            app.getString(R.string.social_info_item_actions),
            trashedLibraryLink.name,
        )
        composeRule.onNodeWithContentDescription(trashedActionLabel).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_sheet_wear_folder").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_sheet_add_folder").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_sheet_remove_folder").assertDoesNotExist()
    }
}
