package app.linkpoint.viewer.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.core.tools.ResolvedLandmark
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
class InventoryLandmarkInspectorRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000901")
    private val landmarksFolderId = UUID.fromString("00000000-0000-4000-8000-000000000902")
    private val favoritesFolderId = UUID.fromString("00000000-0000-4000-8000-000000000903")
    private val landmarkItemId = UUID.fromString("10000000-0000-4000-8000-000000000911")
    private val landmarkAssetId = UUID.fromString("20000000-0000-4000-8000-000000000911")

    private val landmarkItem = InventoryItem(
        id = landmarkItemId,
        parentId = landmarksFolderId,
        name = "Caledon Oxbridge University",
        assetType = InventoryActionLogic.ASSET_LANDMARK,
        invType = 3,
        description = "Main courtyard landing point and orientation plaza",
        assetId = landmarkAssetId,
    )

    private val resolvedEntry = ResolvedLandmark(
        itemId = landmarkItemId,
        assetId = landmarkAssetId,
        name = landmarkItem.name,
        description = landmarkItem.description,
        isFavorite = false,
        regionHandle = MapTiles.regionHandle(1000, 1001),
        regionName = "Caledon Oxbridge",
        gridX = 1000,
        gridY = 1001,
        localX = 128f,
        localY = 128f,
        localZ = 26f,
        status = ResolvedLandmark.Status.RESOLVED,
    )

    private fun buildInventory(items: List<InventoryItem> = listOf(landmarkItem)): InventoryState {
        val root = InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1)
        val landmarks = InventoryFolder(landmarksFolderId, rootId, "Landmarks", 3, 1)
        val favorites = InventoryFolder(favoritesFolderId, rootId, "Favorites", 23, 1)
        return InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to root,
                landmarksFolderId to landmarks,
                favoritesFolderId to favorites,
            ),
            items = mapOf(
                landmarksFolderId to items,
            ),
            loaded = setOf(rootId, landmarksFolderId, favoritesFolderId),
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun setStateFlow(session: ViewerSession, fieldName: String, value: Any?) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<Any?>).value = value
    }

    @Test
    fun inspectorRendersResolvedDestinationAndHandlesShowOnMapAndCopySlurl() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        host.pendingMapDestination.value = null
        host.pendingTabNavigation.value = null
        val inv = buildInventory()
        setStateFlow(host.session, "_state", ConnectionState.CONNECTED)
        setStateFlow(host.session, "_inventory", inv)
        setStateFlow(host.session, "_favoriteLandmarks", emptyList<InventoryItem>())
        setStateFlow(host.session, "_resolvedLandmarks", mapOf(landmarkItemId to resolvedEntry))

        var dismissed = false
        var lastNotice: String? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryLandmarkInspectorSheet(
                    landmark = landmarkItem,
                    inv = inv,
                    host = host,
                    onDismiss = { dismissed = true },
                    onNotice = { lastNotice = it },
                    fetchLandmarkAssetOverride = { null },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_landmark_confirm_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("About Landmark").assertIsDisplayed()
        composeRule.onNodeWithText("Caledon Oxbridge University").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_landmark_inspector_region").assertTextContains("Caledon Oxbridge")
        composeRule.onNodeWithTag("inventory_landmark_inspector_coordinates").assertTextContains("128, 128, 26")
        composeRule.onNodeWithTag("inventory_landmark_inspector_slurl")
            .assertTextContains("secondlife://Caledon%20Oxbridge/128/128/26")

        composeRule.onNodeWithTag("inventory_landmark_inspector_teleport")
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("inventory_landmark_inspector_show_on_map")
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("inventory_landmark_inspector_copy_slurl")
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("inventory_landmark_inspector_favorite")
            .assertIsEnabled()
            .assertHeightIsAtLeast(48.dp)

        // Copy SLurl updates clipboard, label, and notice.
        composeRule.onNodeWithTag("inventory_landmark_inspector_copy_slurl")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val clipboard = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        assertEquals(
            "secondlife://Caledon%20Oxbridge/128/128/26",
            clipboard.primaryClip?.getItemAt(0)?.text?.toString(),
        )
        assertEquals("SLurl copied to clipboard", lastNotice)
        composeRule.onNodeWithText("SLurl Copied").assertIsDisplayed()

        // Show on Map sets pendingMapDestination, switches to MAP tab, and dismisses.
        composeRule.onNodeWithTag("inventory_landmark_inspector_show_on_map")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertTrue(dismissed)
        assertEquals(
            SlurlDestination(region = "Caledon Oxbridge", x = 128, y = 128, z = 26),
            host.pendingMapDestination.value,
        )
        assertEquals("MAP", host.pendingTabNavigation.value?.second)
    }

    @Test
    fun inspectorHidesFavoritesForEmbeddedNotecardLandmarkAndGuardsUnresolvedOrMissingAsset() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        val inv = buildInventory()
        setStateFlow(host.session, "_state", ConnectionState.CONNECTED)
        setStateFlow(host.session, "_inventory", inv)
        setStateFlow(host.session, "_favoriteLandmarks", emptyList<InventoryItem>())
        setStateFlow(host.session, "_resolvedLandmarks", emptyMap<UUID, ResolvedLandmark>())

        val embeddedUnresolved = InventoryItem(
            id = UUID.fromString("30000000-0000-4000-8000-000000000922"),
            parentId = Messages.NULL_UUID,
            name = "Mystery Embedded Spot",
            assetType = InventoryActionLogic.ASSET_LANDMARK,
            invType = 3,
            description = "No coordinate hint",
            assetId = landmarkAssetId,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryLandmarkInspectorSheet(
                    landmark = embeddedUnresolved,
                    inv = inv,
                    host = host,
                    onDismiss = {},
                    fetchLandmarkAssetOverride = { null },
                )
            }
        }
        composeRule.waitForIdle()

        // Embedded notecard landmark hides Pin to Favorites.
        composeRule.onNodeWithTag("inventory_landmark_inspector_favorite").assertDoesNotExist()
        // Unresolved landmark keeps Teleport enabled (assetId != null) but disables map & SLurl copy.
        composeRule.onNodeWithTag("inventory_landmark_inspector_teleport").assertIsEnabled()
        composeRule.onNodeWithTag("inventory_landmark_inspector_show_on_map").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_landmark_inspector_copy_slurl").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_landmark_inspector_region").assertTextContains("—")
        composeRule.onNodeWithTag("inventory_landmark_inspector_unresolved").assertIsDisplayed()
    }

    @Test
    fun inspectorDisablesTeleportWhenAssetIdIsMissing() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        val missingAssetLandmark = landmarkItem.copy(assetId = null, description = "")
        val inv = buildInventory(listOf(missingAssetLandmark))
        setStateFlow(host.session, "_state", ConnectionState.CONNECTED)
        setStateFlow(host.session, "_inventory", inv)
        setStateFlow(host.session, "_favoriteLandmarks", emptyList<InventoryItem>())
        setStateFlow(host.session, "_resolvedLandmarks", emptyMap<UUID, ResolvedLandmark>())

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryLandmarkInspectorSheet(
                    landmark = missingAssetLandmark,
                    inv = inv,
                    host = host,
                    onDismiss = {},
                    fetchLandmarkAssetOverride = { null },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_landmark_inspector_teleport").assertIsNotEnabled()
        composeRule.onNodeWithTag("inventory_landmark_inspector_no_asset").assertIsDisplayed()
    }

    @Test
    fun actionBottomSheetExposesSecondaryLandmarkActionsAndFavoritesToggle() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.reduceMotionEnabled.value = true
        val inv = buildInventory()
        setStateFlow(host.session, "_state", ConnectionState.CONNECTED)
        setStateFlow(host.session, "_inventory", inv)
        setStateFlow(host.session, "_favoriteLandmarks", listOf(landmarkItem))

        var aboutClicked: InventoryItem? = null
        var mapClicked: InventoryItem? = null
        var copyClicked: InventoryItem? = null
        var favoriteClicked: Pair<InventoryItem, Boolean>? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                InventoryActionBottomSheet(
                    target = InventoryTarget.Item(landmarkItem),
                    inv = inv,
                    host = host,
                    onDismiss = {},
                    onPrimaryLandmarkTeleport = {},
                    onAboutLandmark = { aboutClicked = it },
                    onShowLandmarkOnMap = { mapClicked = it },
                    onCopyLandmarkSlurl = { copyClicked = it },
                    onToggleLandmarkFavorite = { item, pinned -> favoriteClicked = item to pinned },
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
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("inventory_sheet_landmark_teleport").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sheet_landmark_about")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("inventory_sheet_landmark_show_on_map")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithTag("inventory_sheet_landmark_copy_slurl")
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.onNodeWithText("Unpin from Favorites").assertIsDisplayed()
        composeRule.onNodeWithTag("inventory_sheet_landmark_favorite")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(landmarkItem, aboutClicked)
        assertEquals(landmarkItem, mapClicked)
        assertEquals(landmarkItem, copyClicked)
        assertEquals(landmarkItem to true, favoriteClicked)
    }
}
