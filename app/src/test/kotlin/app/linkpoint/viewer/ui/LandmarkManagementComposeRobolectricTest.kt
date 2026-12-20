package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.core.tools.ResolvedLandmark
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.ConfirmDestructiveDialog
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

        val writableResolved = ResolvedLandmarkDestination(
            destination = SlurlDestination(region = "Ahern", x = 128, y = 128, z = 30),
            slurl = "secondlife://Ahern/128/128/30",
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
                        resolvedDestination = writableResolved,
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

        // Card container is non-clickable and displays resolved region coordinates
        val rowNode = composeRule.onNodeWithTag("places_landmark_row_${writableItem.id}")
        val _ = rowNode.assertIsDisplayed().assertHasNoClickAction()
        val coordsNode = composeRule.onNodeWithTag("places_landmark_coords_${writableItem.id}", useUnmergedTree = true)
        val _ = coordsNode.assertIsDisplayed().assertTextEquals("Ahern (128, 128, 30)")
        val _ = coordsNode.performClick()
        assertFalse(teleported)

        // Explicit footer buttons: Teleport, Show on Map, Copy SLurl (>= 48.dp)
        val teleportBtn = composeRule.onNodeWithTag("places_landmark_action_teleport_${writableItem.id}")
        val _ = teleportBtn.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertIsEnabled().performClick()
        assertTrue(teleported)

        val mapBtn = composeRule.onNodeWithTag("places_landmark_action_map_${writableItem.id}")
        val _ = mapBtn.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertIsEnabled().performClick()
        assertTrue(showedOnMap)

        val copySlurlBtn = composeRule.onNodeWithTag("places_landmark_action_copy_slurl_${writableItem.id}")
        val _ = copySlurlBtn.assertIsDisplayed().assertHeightIsAtLeast(48.dp).assertIsEnabled().performClick()
        assertTrue(copiedSlurl)

        // Header controls: Star pin toggle and MoreVert (>= 48.dp)
        val pinBtn = composeRule.onNodeWithTag("places_pin_toggle_${writableItem.id}")
        val _ = pinBtn.assertWidthIsAtLeast(48.dp)
        val _ = pinBtn.assertHeightIsAtLeast(48.dp)
        val _ = pinBtn.performClick()
        assertTrue(toggledPin)

        val moreBtn = composeRule.onNodeWithTag("places_landmark_more_${writableItem.id}")
        val _ = moreBtn.assertWidthIsAtLeast(48.dp)
        val _ = moreBtn.assertHeightIsAtLeast(48.dp)

        // Secondary actions in MoreVert: Share QR, Rename, Delete
        val _ = moreBtn.performClick()
        val _ = composeRule.onNodeWithTag("places_landmark_action_share_${writableItem.id}")
            .assertIsEnabled()
            .performClick()
        assertTrue(sharedQr)

        val _ = moreBtn.performClick()
        val _ = composeRule.onNodeWithTag("places_landmark_action_edit_${writableItem.id}")
            .assertIsEnabled()
            .performClick()
        assertTrue(renamed)

        val _ = moreBtn.performClick()
        val _ = composeRule.onNodeWithTag("places_landmark_action_delete_${writableItem.id}")
            .assertIsEnabled()
            .performClick()
        assertTrue(deleted)

        // Disconnected / read-only Library card disables Teleport, pin, Rename, and Delete
        // while keeping Show on Map, Copy SLurl, and Share QR enabled
        val _ = composeRule.onNodeWithTag("places_landmark_action_teleport_${libraryItem.id}").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("places_landmark_action_map_${libraryItem.id}").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("places_landmark_action_copy_slurl_${libraryItem.id}").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("places_pin_toggle_${libraryItem.id}").assertIsNotEnabled()
        val libraryMore = composeRule.onNodeWithTag("places_landmark_more_${libraryItem.id}")
        val _ = libraryMore.performClick()
        val _ = composeRule.onNodeWithTag("places_landmark_action_share_${libraryItem.id}").assertIsEnabled()
        val _ = composeRule.onNodeWithTag("places_landmark_action_edit_${libraryItem.id}").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("places_landmark_action_delete_${libraryItem.id}").assertIsNotEnabled()
    }

    @Test
    fun placesLandmarkRowHidesFooterActionsInReorderMode() {
        val item = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Favorite Plaza",
            assetType = 3,
            invType = 3,
            description = "Pinned spot",
            assetId = UUID.randomUUID(),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PlacesLandmarkRow(
                    item = item,
                    isPinned = true,
                    canTeleport = true,
                    canTogglePin = true,
                    canEdit = true,
                    canDelete = true,
                    onTeleport = {},
                    onTogglePin = {},
                    onCopySlurl = {},
                    onShareSlurl = {},
                    onPreviewOnMap = {},
                    onEdit = {},
                    onDelete = {},
                    reorderMode = true,
                    canMoveUp = false,
                    canMoveDown = true,
                    onMoveUp = {},
                    onMoveDown = {},
                )
            }
        }

        composeRule.onNodeWithTag("places_landmark_action_teleport_${item.id}").assertDoesNotExist()
        composeRule.onNodeWithTag("places_landmark_action_map_${item.id}").assertDoesNotExist()
        composeRule.onNodeWithTag("places_landmark_action_copy_slurl_${item.id}").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("places_favorite_move_up_${item.id}")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("places_favorite_move_down_${item.id}")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
    }

    @Test
    fun placesHomeActionsBarDisplaysCoordinatesAndEnforces48DpTargetsAndGating() {
        var teleportHomeClicked = false
        var setHomeClicked = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column {
                    PlacesHomeActionsBar(
                        currentRegion = RegionInfo(name = "Ahern", access = 13, handle = 1L),
                        currentPosition = Vec3(128.7f, 64.2f, 30.9f),
                        canTeleportHome = true,
                        canSetHome = true,
                        onTeleportHome = { teleportHomeClicked = true },
                        onSetHome = { setHomeClicked = true },
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("places_home_current_location", useUnmergedTree = true)
            .assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_teleport_home_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
            .performClick()
        assertTrue(teleportHomeClicked)

        val _ = composeRule.onNodeWithTag("places_set_home_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsEnabled()
            .performClick()
        assertTrue(setHomeClicked)
    }

    @Test
    fun placesDrawerRendersHomeActionsAndResolvedLandmarkCardsInModalAndEmbeddedModes() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val rootId = UUID.randomUUID()
        val favFolderId = UUID.randomUUID()
        val favItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = favFolderId,
            name = "Ahern Plaza",
            assetType = ViewerSession.FT_LANDMARK,
            invType = ViewerSession.FT_LANDMARK,
            description = "Central hub",
            assetId = UUID.randomUUID(),
        )
        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                favFolderId to InventoryFolder(favFolderId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
            ),
            items = mapOf(favFolderId to listOf(favItem)),
            loaded = setOf(favFolderId),
        )
        val resolved = ResolvedLandmark(
            itemId = favItem.id,
            assetId = favItem.assetId!!,
            name = favItem.name,
            description = favItem.description,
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

        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(host.session, "_region", RegionInfo(name = "Ahern", access = 13, handle = 1L))
        setSessionFlow(host.session, "_agentPosition", Vec3(128f, 64f, 30f))
        setSessionFlow(host.session, "_inventory", inv)
        setSessionFlow(host.session, "_favoriteLandmarks", listOf(favItem))
        setSessionFlow(host.session, "_allLandmarks", listOf(favItem))
        setSessionFlow(host.session, "_resolvedLandmarks", mapOf(favItem.id to resolved))
        host.openPlacesDrawer(PlacesTab.FAVORITES)

        var embedded by androidx.compose.runtime.mutableStateOf(true)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    PlacesDrawer(
                        host = host,
                        onDismiss = host::closePlacesDrawer,
                        modifier = Modifier.fillMaxSize(),
                        embeddedInSheet = embedded,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        try {
            // Embedded mode displays Home actions bar and resolved landmark card with explicit footer
            val _ = composeRule.onNodeWithTag("places_home_actions_bar").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("places_teleport_home_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertIsEnabled()
            val _ = composeRule.onNodeWithTag("places_set_home_button")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assertIsEnabled()
            val _ = composeRule.onNodeWithTag("places_landmark_coords_${favItem.id}", useUnmergedTree = true)
                .assertIsDisplayed()
                .assertTextEquals("Ahern (128, 128, 25)")
            val _ = composeRule.onNodeWithTag("places_landmark_action_teleport_${favItem.id}")
                .assertIsDisplayed()
                .assertIsEnabled()

            // Modal mode also inherits Home actions bar from shared placesPanelContent
            embedded = false
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("places_home_actions_bar").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("places_teleport_home_button").assertIsDisplayed().assertIsEnabled()
            val _ = composeRule.onNodeWithTag("places_set_home_button").assertIsDisplayed().assertIsEnabled()

            // RLVa @tplm=n disables Teleport Home and landmark Teleport while keeping Set Home, Map, and Copy SLurl enabled
            val lockSource = UUID(0L, 9999L)
            host.session.setRlvaEnabled(true)
            host.rlvaEnabled.value = true
            val _ = host.session.rlva.processCommand(lockSource, "Lock", "@tplm=n")
            setSessionFlow(host.session, "_rlvaRestrictions", host.session.rlva.activeRestrictions())
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("places_teleport_home_button").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("places_set_home_button").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("places_landmark_action_teleport_${favItem.id}").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("places_landmark_action_map_${favItem.id}").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("places_landmark_action_copy_slurl_${favItem.id}").assertIsEnabled()

            // RLVa @tploc=n also disables Teleport Home while keeping Set Home enabled
            host.session.rlva.clearAll()
            val _ = host.session.rlva.processCommand(lockSource, "Lock", "@tploc=n")
            setSessionFlow(host.session, "_rlvaRestrictions", host.session.rlva.activeRestrictions())
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("places_teleport_home_button").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("places_set_home_button").assertIsEnabled()

            // Reconnecting / disconnected state disables Teleport Home, Set Home, and card Teleport while keeping Map and Copy SLurl enabled
            host.session.rlva.clearAll()
            setSessionFlow(host.session, "_rlvaRestrictions", host.session.rlva.activeRestrictions())
            host.session.setRlvaEnabled(false)
            host.rlvaEnabled.value = false
            setSessionFlow(host.session, "_state", ConnectionState.RECONNECTING)
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithTag("places_teleport_home_button").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("places_set_home_button").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("places_landmark_row_${favItem.id}").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("places_landmark_action_teleport_${favItem.id}").assertIsNotEnabled()
            val _ = composeRule.onNodeWithTag("places_landmark_action_map_${favItem.id}").assertIsEnabled()
            val _ = composeRule.onNodeWithTag("places_landmark_action_copy_slurl_${favItem.id}").assertIsEnabled()
        } finally {
            host.session.rlva.clearAll()
            setSessionFlow(host.session, "_rlvaRestrictions", host.session.rlva.activeRestrictions())
            host.session.setRlvaEnabled(false)
            host.rlvaEnabled.value = false
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(session: ViewerSession, fieldName: String, value: T) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<T>).value = value
    }
}
