package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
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
import app.linkpoint.core.model.WearableType
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class InventoryCreateMenuAndScriptSheetUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val scriptsFolderId = UUID.fromString("00000000-0000-4000-8000-000000000010")
    private val trashId = UUID.fromString("00000000-0000-4000-8000-000000000014")
    private val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
    private val libScriptsId = UUID.fromString("00000000-0000-4000-8000-000000000110")
    private val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

    private val personalScript = InventoryItem(
        id = UUID.fromString("10000000-0000-4000-8000-000000000010"),
        parentId = scriptsFolderId,
        name = "Door Opener",
        assetType = InventoryActionLogic.ASSET_SCRIPT,
        invType = 10,
        description = "",
        assetId = UUID.fromString("90000000-0000-4000-8000-000000000010"),
        baseMask = InventoryItem.PERM_ALL,
        ownerMask = InventoryItem.PERM_ALL,
    )

    private val libraryScript = InventoryItem(
        id = UUID.fromString("20000000-0000-4000-8000-000000000010"),
        parentId = libScriptsId,
        name = "Example Hovertext",
        assetType = InventoryActionLogic.ASSET_SCRIPT,
        invType = 10,
        description = "",
        assetId = UUID.fromString("90000000-0000-4000-8000-000000000011"),
        ownerId = libOwnerId,
    )

    private val trashScriptLink = InventoryItem(
        id = UUID.fromString("30000000-0000-4000-8000-000000000010"),
        parentId = trashId,
        name = "Trashed Door Link",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 10,
        description = "",
        assetId = personalScript.id,
    )

    private val libraryScriptLink = InventoryItem(
        id = UUID.fromString("30000000-0000-4000-8000-000000000011"),
        parentId = libScriptsId,
        name = "Library Door Link",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 10,
        description = "",
        assetId = personalScript.id,
        ownerId = libOwnerId,
    )

    private val personalScriptLink = InventoryItem(
        id = UUID.fromString("30000000-0000-4000-8000-000000000012"),
        parentId = scriptsFolderId,
        name = "Personal Door Link",
        assetType = InventoryActionLogic.ASSET_LINK,
        invType = 10,
        description = "",
        assetId = personalScript.id,
    )

    private fun sampleState(): InventoryState = InventoryState(
        rootId = rootId,
        libraryRootId = libRootId,
        libraryOwnerId = libOwnerId,
        folders = linkedMapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            scriptsFolderId to InventoryFolder(scriptsFolderId, rootId, "Scripts", 10, 1),
            trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
            libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
            libScriptsId to InventoryFolder(libScriptsId, libRootId, "Library Scripts", 10, 1),
        ),
        items = linkedMapOf(
            scriptsFolderId to listOf(personalScript, personalScriptLink),
            trashId to listOf(trashScriptLink),
            libScriptsId to listOf(libraryScript, libraryScriptLink),
        ),
        loaded = setOf(rootId, scriptsFolderId, trashId, libRootId, libScriptsId),
    )

    @Suppress("UNCHECKED_CAST")
    private fun setSessionInventory(session: ViewerSession, state: InventoryState) {
        val field = ViewerSession::class.java.getDeclaredField("_inventory")
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<InventoryState>).value = state
    }

    @Test
    fun toolbarCreateMenuExposesAllCreationOptionsAndWearableSubtypes() {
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

        // Tap unified "+" create menu in writable personal root folder.
        composeRule.onNodeWithTag("inventory_create_menu")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_create_menu_sheet").assertIsDisplayed()
        for (tag in listOf(
            "inventory_new_folder",
            "inventory_new_notecard",
            "inventory_new_script",
            "inventory_new_clothes",
            "inventory_new_body_parts",
            "inventory_upload_asset",
        )) {
            composeRule.onNodeWithTag(tag).performScrollTo().assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }

        // Open New Clothes -> verify all 13 non-body-part wearable types (codes 4..16).
        composeRule.onNodeWithTag("inventory_new_clothes").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val clothingTypes = WearableType.entries.filterNot { it.isBodyPart }
        assertEquals(13, clothingTypes.size)
        for (wt in clothingTypes) {
            composeRule.onNodeWithTag("inventory_create_wearable_${wt.name.lowercase()}")
                .performScrollTo()
                .assertIsDisplayed()
        }

        // Navigate back to root and open New Body Parts -> verify all 4 body-part types (codes 0..3).
        composeRule.onNodeWithTag("inventory_create_menu_back").assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_new_body_parts").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val bodyPartTypes = WearableType.entries.filter { it.isBodyPart }
        assertEquals(4, bodyPartTypes.size)
        for (wt in bodyPartTypes) {
            composeRule.onNodeWithTag("inventory_create_wearable_${wt.name.lowercase()}")
                .performScrollTo()
                .assertIsDisplayed()
        }
    }

    @Test
    fun toolbarCreateMenuIsHiddenInTrashFolder() {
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

        composeRule.onNodeWithText("Trash").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_create_menu").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_empty_trash").assertIsDisplayed()
    }

    @Test
    fun folderActionSheetShowsScriptAndWearableCreationForWritableFolder() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val state = sampleState()
        setSessionInventory(host.session, state)
        val scriptsFolder = state.folders.getValue(scriptsFolderId)
        var newScriptFolder: UUID? = null
        var newClothesFolder: UUID? = null
        var newBodyPartsFolder: UUID? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryActionBottomSheet(
                    target = InventoryTarget.Folder(scriptsFolder),
                    inv = state,
                    host = host,
                    onDismiss = {},
                    onPrimaryLandmarkTeleport = {},
                    onPrimaryReadNotecard = {},
                    onPreviewTexture = {},
                    onEditNotecard = {},
                    onNewNotecard = {},
                    onNewScript = { newScriptFolder = it },
                    onNewClothes = { newClothesFolder = it },
                    onNewBodyParts = { newBodyPartsFolder = it },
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

        composeRule.onNodeWithTag("inventory_sheet_new_notecard").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sheet_new_script").performScrollTo().assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("inventory_sheet_new_clothes").performScrollTo().assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("inventory_sheet_new_body_parts").performScrollTo().assertIsDisplayed().performSemanticsAction(SemanticsActions.OnClick)

        assertEquals(scriptsFolderId, newScriptFolder)
        assertEquals(scriptsFolderId, newClothesFolder)
        assertEquals(scriptsFolderId, newBodyPartsFolder)
    }

    @Test
    fun itemActionSheetShowsEditScriptForPersonalScriptAndViewScriptForLibraryScript() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val state = sampleState()
        setSessionInventory(host.session, state)
        val opened = mutableListOf<InventoryItem>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryActionBottomSheet(
                    target = InventoryTarget.Item(personalScript),
                    inv = state,
                    host = host,
                    onDismiss = {},
                    onPrimaryLandmarkTeleport = {},
                    onPrimaryReadNotecard = {},
                    onPreviewTexture = {},
                    onEditNotecard = {},
                    onOpenScript = { opened += it },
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

        composeRule.onNodeWithTag("inventory_sheet_edit_script").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("inventory_sheet_view_script").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_sheet_edit_script").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf(personalScript), opened)
    }

    @Test
    fun itemActionSheetShowsViewScriptForLibraryScript() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val state = sampleState()
        setSessionInventory(host.session, state)
        val opened = mutableListOf<InventoryItem>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryActionBottomSheet(
                    target = InventoryTarget.Item(libraryScript),
                    inv = state,
                    host = host,
                    onDismiss = {},
                    onPrimaryLandmarkTeleport = {},
                    onPrimaryReadNotecard = {},
                    onPreviewTexture = {},
                    onEditNotecard = {},
                    onOpenScript = { opened += it },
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

        composeRule.onNodeWithTag("inventory_sheet_view_script").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("inventory_sheet_edit_script").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_sheet_view_script").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf(libraryScript), opened)
    }

    @Test
    fun itemActionSheetPassesOriginalScriptLinkItemToOnOpenScript() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val state = sampleState()
        setSessionInventory(host.session, state)
        val opened = mutableListOf<InventoryItem>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryActionBottomSheet(
                    target = InventoryTarget.Item(trashScriptLink),
                    inv = state,
                    host = host,
                    onDismiss = {},
                    onPrimaryLandmarkTeleport = {},
                    onPrimaryReadNotecard = {},
                    onPreviewTexture = {},
                    onEditNotecard = {},
                    onOpenScript = { opened += it },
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

        composeRule.onNodeWithTag("inventory_sheet_view_script").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sheet_edit_script").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_sheet_view_script").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf(trashScriptLink), opened)
    }

    @Test
    fun trashScriptLinkOpensReadOnlyViaPrimaryTapAndActionSheet() {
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

        composeRule.onNodeWithText("Trash").performClick()
        composeRule.waitForIdle()

        // Primary tap on a Trash script link opens the action sheet with View Script.
        composeRule.onNodeWithText(trashScriptLink.name).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_sheet_view_script").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sheet_edit_script").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_sheet_view_script").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(personalScript.name).assertIsDisplayed()
        composeRule.onNodeWithTag("lsl_read_only_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("lsl_save_compile_button").assertDoesNotExist()

        composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()

        // Action sheet via overflow button also opens the resolved script read-only.
        composeRule.onNodeWithContentDescription("Item actions, ${trashScriptLink.name}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_sheet_view_script").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sheet_view_script").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(personalScript.name).assertIsDisplayed()
        composeRule.onNodeWithTag("lsl_read_only_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("lsl_save_compile_button").assertDoesNotExist()
    }

    @Test
    fun libraryScriptLinkOpensReadOnlyViaPrimaryTapAndActionSheet() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        setSessionInventory(host.session, sampleState())
        host.subViews.select(ScreenSubViewRegistry.SCREEN_INVENTORY, "library")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryScreen(host = host)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Library Scripts").performClick()
        composeRule.waitForIdle()

        // Primary tap on a Library script link opens the resolved script in read-only mode.
        composeRule.onNodeWithText(libraryScriptLink.name).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(personalScript.name).assertIsDisplayed()
        composeRule.onNodeWithTag("lsl_read_only_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("lsl_save_compile_button").assertDoesNotExist()

        composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()

        // Action sheet shows View Script and opens the resolved script in read-only mode.
        composeRule.onNodeWithContentDescription("Item actions, ${libraryScriptLink.name}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_sheet_view_script").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sheet_edit_script").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_sheet_view_script").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithText(personalScript.name).assertIsDisplayed()
        composeRule.onNodeWithTag("lsl_read_only_badge").assertIsDisplayed()
        composeRule.onNodeWithTag("lsl_save_compile_button").assertDoesNotExist()
    }

    @Test
    fun personalScriptLinkOpensEditableViaPrimaryTapAndActionSheet() {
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

        composeRule.onNodeWithText("Scripts").performClick()
        composeRule.waitForIdle()

        // Primary tap on a personal script link opens the resolved script in editable mode.
        composeRule.onNodeWithText(personalScriptLink.name).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lsl_read_only_badge").assertDoesNotExist()
        composeRule.onNodeWithTag("lsl_save_compile_button").assertIsDisplayed()

        composeRule.onNodeWithTag("tool_panel_close").performClick()
        composeRule.waitForIdle()

        // Action sheet shows Edit Script and opens the resolved script in editable mode.
        composeRule.onNodeWithContentDescription("Item actions, ${personalScriptLink.name}").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("inventory_sheet_edit_script").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sheet_view_script").assertDoesNotExist()
        composeRule.onNodeWithTag("inventory_sheet_edit_script").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("lsl_read_only_badge").assertDoesNotExist()
        composeRule.onNodeWithTag("lsl_save_compile_button").assertIsDisplayed()
    }
}
