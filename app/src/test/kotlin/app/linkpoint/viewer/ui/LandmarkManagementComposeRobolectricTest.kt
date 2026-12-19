package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.core.tools.ResolvedLandmark
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class LandmarkManagementComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun worldMapLandmarksPanelOverflowMenuDispatchesShareEditDeleteAndEnforces48DpTarget() {
        val writableId = UUID.randomUUID()
        val libraryId = UUID.randomUUID()
        val writableLm = ResolvedLandmark(
            itemId = writableId,
            assetId = UUID.randomUUID(),
            name = "Ahern Plaza",
            description = "Central hub",
            isFavorite = true,
            regionHandle = MapTiles.regionHandle(1000, 1000),
            regionName = "Ahern",
            gridX = 1000,
            gridY = 1000,
            localX = 128f,
            localY = 128f,
            localZ = 25f,
            status = ResolvedLandmark.Status.RESOLVED,
        )
        val libraryLm = ResolvedLandmark(
            itemId = libraryId,
            assetId = UUID.randomUUID(),
            name = "Library Hub",
            description = "Read-only",
            isFavorite = false,
            regionHandle = MapTiles.regionHandle(1001, 1000),
            regionName = "Welcome Island",
            gridX = 1001,
            gridY = 1000,
            status = ResolvedLandmark.Status.RESOLVED,
        )

        var shared: ResolvedLandmark? = null
        var edited: ResolvedLandmark? = null
        var deleted: ResolvedLandmark? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMapLandmarksPanel(
                    landmarks = listOf(writableLm, libraryLm),
                    onLocateLandmark = {},
                    onTeleportLandmark = {},
                    onRefreshLandmarks = {},
                    onShareSlurl = { shared = it },
                    onEditLandmark = { edited = it },
                    onDeleteLandmark = { deleted = it },
                    canMutateLandmark = { it.itemId != libraryId },
                )
            }
        }

        val writableMore = composeRule.onNodeWithTag("world_map_landmark_more_$writableId")
        val _ = writableMore.assertIsDisplayed()
        val _ = writableMore.assertWidthIsAtLeast(48.dp)
        val _ = writableMore.assertHeightIsAtLeast(48.dp)

        // Share SLurl
        val _ = writableMore.performClick()
        val _ = composeRule.onNodeWithTag("world_map_landmark_action_share_$writableId").performClick()
        assertEquals(writableId, shared?.itemId)

        // Edit
        val _ = writableMore.performClick()
        val _ = composeRule.onNodeWithTag("world_map_landmark_action_edit_$writableId")
            .assertIsEnabled()
            .performClick()
        assertEquals(writableId, edited?.itemId)

        // Delete
        val _ = writableMore.performClick()
        val _ = composeRule.onNodeWithTag("world_map_landmark_action_delete_$writableId")
            .assertIsEnabled()
            .performClick()
        assertEquals(writableId, deleted?.itemId)

        // Read-only library landmark disables Edit and Delete while keeping Share SLurl enabled
        val libraryMore = composeRule.onNodeWithTag("world_map_landmark_more_$libraryId")
        val _ = libraryMore.performClick()
        val _ = composeRule.onNodeWithTag("world_map_landmark_action_share_$libraryId").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("world_map_landmark_action_edit_$libraryId").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("world_map_landmark_action_delete_$libraryId").assertIsNotEnabled()
    }

    @Test
    fun editLandmarkDialogSanitizesNameAndDescriptionAndDisablesBlankSave() {
        var savedName: String? = null
        var savedDesc: String? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                EditLandmarkDialog(
                    initialName = "Old Name",
                    initialDescription = "Old Desc",
                    enabled = true,
                    onDismiss = {},
                    onSave = { n, d ->
                        savedName = n
                        savedDesc = d
                    },
                )
            }
        }

        val saveBtn = composeRule.onNodeWithTag("landmark_edit_save_button")
        val _ = saveBtn.assertHeightIsAtLeast(48.dp)
        val _ = saveBtn.assertIsEnabled()

        val nameField = composeRule.onNodeWithTag("landmark_edit_name_input")
        nameField.performTextClearance()
        val _ = saveBtn.assertIsNotEnabled()

        nameField.performTextInput("  New Haven  ")
        val descField = composeRule.onNodeWithTag("landmark_edit_description_input")
        descField.performTextClearance()
        descField.performTextInput("  Great sunset spot  ")

        val _ = saveBtn.assertIsEnabled().performClick()
        assertEquals("New Haven", savedName)
        assertEquals("Great sunset spot", savedDesc)
    }

    @Test
    fun confirmDestructiveDialogForLandmarkDeletionDispatchesConfirmWith48DpTargets() {
        var confirmed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ConfirmDestructiveDialog(
                    title = "Delete Landmark?",
                    message = "Move \"Ahern Plaza\" to Trash?",
                    confirmLabel = "Delete",
                    confirmTestTag = "places_delete_landmark_confirm",
                    dismissTestTag = "places_delete_landmark_dismiss",
                    onConfirm = { confirmed = true },
                    onDismiss = {},
                )
            }
        }

        val confirmBtn = composeRule.onNodeWithTag("places_delete_landmark_confirm")
        val dismissBtn = composeRule.onNodeWithTag("places_delete_landmark_dismiss")
        val _ = confirmBtn.assertHeightIsAtLeast(48.dp)
        val _ = dismissBtn.assertHeightIsAtLeast(48.dp)
        val _ = confirmBtn.performClick()
        assertTrue(confirmed)
    }

    @Test
    fun placesLandmarkRowOverflowMenuExposesAllFiveActionsAndEnforces48DpAndGuards() {
        val folderId = UUID.randomUUID()
        val writableItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = folderId,
            name = "Ahern Plaza",
            assetType = 3,
            invType = 3,
            description = "Ahern (128, 128, 30)",
            assetId = UUID.randomUUID(),
        )
        val libraryItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = folderId,
            name = "Library Hub",
            assetType = 3,
            invType = 3,
            description = "Welcome Island (128, 128, 25)",
            assetId = UUID.randomUUID(),
        )

        var teleported = false
        var toggledPin = false
        var copiedSlurl = false
        var sharedQr = false
        var showedOnMap = false
        var renamed = false
        var deleted = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column {
                    PlacesLandmarkRow(
                        item = writableItem,
                        isPinned = true,
                        canTeleport = true,
                        canTogglePin = true,
                        canEdit = true,
                        canDelete = true,
                        onTeleport = { teleported = true },
                        onTogglePin = { toggledPin = true },
                        onCopySlurl = { copiedSlurl = true },
                        onShareSlurl = { sharedQr = true },
                        onPreviewOnMap = { showedOnMap = true },
                        onEdit = { renamed = true },
                        onDelete = { deleted = true },
                    )
                    PlacesLandmarkRow(
                        item = libraryItem,
                        isPinned = false,
                        canTeleport = false,
                        canTogglePin = false,
                        canEdit = false,
                        canDelete = false,
                        onTeleport = {},
                        onTogglePin = {},
                        onCopySlurl = {},
                        onShareSlurl = {},
                        onPreviewOnMap = {},
                        onEdit = {},
                        onDelete = {},
                    )
                }
            }
        }

        // Row tap-to-teleport and Star pin toggle (>= 48.dp)
        val _ = composeRule.onNodeWithTag("places_landmark_row_${writableItem.id}").performClick()
        assertTrue(teleported)

        val pinBtn = composeRule.onNodeWithTag("places_pin_toggle_${writableItem.id}")
        val _ = pinBtn.assertWidthIsAtLeast(48.dp)
        val _ = pinBtn.assertHeightIsAtLeast(48.dp)
        val _ = pinBtn.performClick()
        assertTrue(toggledPin)

        val moreBtn = composeRule.onNodeWithTag("places_landmark_more_${writableItem.id}")
        val _ = moreBtn.assertWidthIsAtLeast(48.dp)
        val _ = moreBtn.assertHeightIsAtLeast(48.dp)

        // 1. Copy SLurl
        val _ = moreBtn.performClick()
        val _ = composeRule.onNodeWithTag("places_landmark_action_copy_slurl_${writableItem.id}")
            .assertIsEnabled()
            .performClick()
        assertTrue(copiedSlurl)

        // 2. Share QR
        val _ = moreBtn.performClick()
        val _ = composeRule.onNodeWithTag("places_landmark_action_share_${writableItem.id}")
            .assertIsEnabled()
            .performClick()
        assertTrue(sharedQr)

        // 3. Show on Map
        val _ = moreBtn.performClick()
        val _ = composeRule.onNodeWithTag("places_landmark_action_map_${writableItem.id}")
            .assertIsEnabled()
            .performClick()
        assertTrue(showedOnMap)

        // 4. Rename
        val _ = moreBtn.performClick()
        val _ = composeRule.onNodeWithTag("places_landmark_action_edit_${writableItem.id}")
            .assertIsEnabled()
            .performClick()
        assertTrue(renamed)

        // 5. Delete
        val _ = moreBtn.performClick()
        val _ = composeRule.onNodeWithTag("places_landmark_action_delete_${writableItem.id}")
            .assertIsEnabled()
            .performClick()
        assertTrue(deleted)

        // Disconnected / read-only Library row disables teleport, pin, Rename, and Delete
        // while keeping Copy SLurl, Share QR, and Show on Map available
        val _ = composeRule.onNodeWithTag("places_landmark_row_${libraryItem.id}").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("places_pin_toggle_${libraryItem.id}").assertIsNotEnabled()
        val libraryMore = composeRule.onNodeWithTag("places_landmark_more_${libraryItem.id}")
        val _ = libraryMore.performClick()
        val _ = composeRule.onNodeWithTag("places_landmark_action_copy_slurl_${libraryItem.id}").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("places_landmark_action_share_${libraryItem.id}").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("places_landmark_action_map_${libraryItem.id}").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("places_landmark_action_edit_${libraryItem.id}").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("places_landmark_action_delete_${libraryItem.id}").assertIsNotEnabled()
    }
}
