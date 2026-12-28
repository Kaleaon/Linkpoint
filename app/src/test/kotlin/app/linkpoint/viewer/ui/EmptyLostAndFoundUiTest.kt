package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryState
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class EmptyLostAndFoundUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val lostAndFoundId = UUID.fromString("00000000-0000-4000-8000-000000000010")
    private val libraryRootId = UUID.fromString("00000000-0000-4000-8000-000000000900")
    private val libraryLostAndFoundId = UUID.fromString("00000000-0000-4000-8000-000000000910")

    private fun sampleState(): InventoryState = InventoryState(
        rootId = rootId,
        libraryRootId = libraryRootId,
        folders = mapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            lostAndFoundId to InventoryFolder(lostAndFoundId, rootId, "Lost And Found", 16, 1),
            libraryRootId to InventoryFolder(libraryRootId, null, "Library", 8, 1),
            libraryLostAndFoundId to InventoryFolder(libraryLostAndFoundId, libraryRootId, "Lost And Found", 16, 1),
        ),
        loaded = setOf(rootId, lostAndFoundId, libraryRootId, libraryLostAndFoundId),
    )

    @Test
    fun actionSheetShowsEmptyLostAndFoundForPersonalFolderAndInvokesCallback() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val inv = sampleState()
        val folder = inv.folders[lostAndFoundId]!!
        var requested = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryActionBottomSheet(
                    target = InventoryTarget.Folder(folder),
                    inv = inv,
                    host = app.host,
                    onDismiss = {},
                    onPrimaryLandmarkTeleport = {},
                    onPrimaryReadNotecard = {},
                    onPreviewTexture = {},
                    onEditNotecard = {},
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
                    onEmptyLostAndFoundRequest = { requested += 1 },
                )
            }
        }
        composeRule.waitForIdle()

        val row = composeRule.onNodeWithTag("inventory_sheet_empty_lost_and_found")
        val _ = row.performScrollTo()
        val _ = row.assertIsDisplayed()
        val _ = row.assertHeightIsAtLeast(48.dp)
        val _ = row.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertEquals(1, requested)
    }

    @Test
    fun actionSheetHidesEmptyLostAndFoundForLibraryLostAndFoundFolder() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val inv = sampleState()
        val libFolder = inv.folders[libraryLostAndFoundId]!!

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryActionBottomSheet(
                    target = InventoryTarget.Folder(libFolder),
                    inv = inv,
                    host = app.host,
                    onDismiss = {},
                    onPrimaryLandmarkTeleport = {},
                    onPrimaryReadNotecard = {},
                    onPreviewTexture = {},
                    onEditNotecard = {},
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
                    onEmptyLostAndFoundRequest = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_sheet_empty_lost_and_found").assertDoesNotExist()
    }
}
