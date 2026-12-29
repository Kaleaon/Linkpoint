package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.model.TeleportHistoryState
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.PrefsKeyRegistry
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi", application = TestLinkpointApp::class)
class PlacesFolderTreeFavoritesHistoryTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(session: ViewerSession, fieldName: String, value: T) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        (field.get(session) as MutableStateFlow<T>).value = value
    }

    @Test
    fun prefsFavoriteLandmarkOrderIsScopedPerAvatarAndGridAndRegisteredInKeyRegistry() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val prefs = Prefs(app)
        val id1 = UUID.randomUUID()
        val id2 = UUID.randomUUID()
        val id3 = UUID.randomUUID()

        prefs.saveFavoriteLandmarkOrder(Grid.AGNI.key, "Alice Resident", listOf(id2, id1))
        prefs.saveFavoriteLandmarkOrder(Grid.AGNI.key, "Bob Resident", listOf(id3))
        prefs.saveFavoriteLandmarkOrder(Grid.ADITI.key, "Alice Resident", listOf(id1, id3))

        assertEquals(listOf(id2, id1), prefs.loadFavoriteLandmarkOrder(Grid.AGNI.key, "Alice Resident"))
        assertEquals(listOf(id3), prefs.loadFavoriteLandmarkOrder(Grid.AGNI.key, "Bob Resident"))
        assertEquals(listOf(id1, id3), prefs.loadFavoriteLandmarkOrder(Grid.ADITI.key, "Alice Resident"))

        // Empty list clears persisted order
        prefs.saveFavoriteLandmarkOrder(Grid.AGNI.key, "Alice Resident", emptyList())
        assertTrue(prefs.loadFavoriteLandmarkOrder(Grid.AGNI.key, "Alice Resident").isEmpty())

        // PrefsKeyRegistry recognizes the prefix key
        val resolved = PrefsKeyRegistry.resolve("${Prefs.KEY_FAVORITES_ORDER_V1_PREFIX}agni_alice_resident")
        assertNotNull("favorites_order_v1_ prefix must be registered in PrefsKeyRegistry", resolved)
    }

    @Test
    fun placesUiLogicReordersFavoritesFiltersAndGroupsHistoryByDate() {
        val a = UUID.randomUUID()
        val b = UUID.randomUUID()
        val c = UUID.randomUUID()
        assertEquals(listOf(b, a, c), PlacesUiLogic.reorderFavoriteIds(listOf(a, b, c), b, -1))
        assertEquals(listOf(a, c, b), PlacesUiLogic.reorderFavoriteIds(listOf(a, b, c), b, 1))
        assertEquals(listOf(a, b, c), PlacesUiLogic.reorderFavoriteIds(listOf(a, b, c), a, -1))
        assertEquals(listOf(a, b, c), PlacesUiLogic.reorderFavoriteIds(listOf(a, b, c), c, 1))

        val zone = ZoneId.of("UTC")
        val now = ZonedDateTime.of(2026, 6, 15, 14, 0, 0, 0, zone).toInstant().toEpochMilli()
        val todayEntry = TeleportHistoryEntry(
            regionName = "Ahern",
            regionHandle = 1L,
            x = 128f,
            y = 128f,
            z = 25f,
            timestampMs = ZonedDateTime.of(2026, 6, 15, 9, 30, 0, 0, zone).toInstant().toEpochMilli(),
        )
        val yesterdayEntry = TeleportHistoryEntry(
            regionName = "SandBox Cordova",
            regionHandle = 2L,
            x = 64f,
            y = 192f,
            z = 30f,
            timestampMs = ZonedDateTime.of(2026, 6, 14, 20, 0, 0, 0, zone).toInstant().toEpochMilli(),
        )
        val earlierEntry = TeleportHistoryEntry(
            regionName = "Morris",
            regionHandle = 3L,
            x = 10f,
            y = 20f,
            z = 40f,
            timestampMs = ZonedDateTime.of(2026, 6, 10, 12, 0, 0, 0, zone).toInstant().toEpochMilli(),
        )
        val all = listOf(todayEntry, yesterdayEntry, earlierEntry)

        assertEquals(3, PlacesUiLogic.filterHistory(all, "").size)
        assertEquals(listOf(yesterdayEntry), PlacesUiLogic.filterHistory(all, "cordova"))
        assertEquals(listOf(todayEntry), PlacesUiLogic.filterHistory(all, "128, 128"))

        val sections = PlacesUiLogic.groupHistoryByDate(all, nowMs = now, zoneId = zone)
        assertEquals(
            listOf(HistoryDateBucket.TODAY, HistoryDateBucket.YESTERDAY, HistoryDateBucket.EARLIER),
            sections.map { it.bucket },
        )
        assertEquals(listOf(todayEntry), sections[0].entries)
        assertEquals(listOf(yesterdayEntry), sections[1].entries)
        assertEquals(listOf(earlierEntry), sections[2].entries)
    }

    @Test
    fun landmarksTabShowsCollapsibleFolderTreeNewFolderButtonAndSwitchesToFlatSearchWithPaths() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val rootId = UUID.randomUUID()
        val landmarksRootId = UUID.randomUUID()
        val clubsFolderId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val clubLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = clubsFolderId,
            name = "Neon Lounge",
            assetType = ViewerSession.FT_LANDMARK,
            invType = ViewerSession.FT_LANDMARK,
            description = "Ahern (128, 128, 25)",
            assetId = UUID.randomUUID(),
        )
        val rootLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = landmarksRootId,
            name = "Home Loft",
            assetType = ViewerSession.FT_LANDMARK,
            invType = ViewerSession.FT_LANDMARK,
            description = "Morris (64, 64, 30)",
            assetId = UUID.randomUUID(),
        )

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                landmarksRootId to InventoryFolder(landmarksRootId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
                clubsFolderId to InventoryFolder(clubsFolderId, landmarksRootId, "Clubs", -1, 1),
                favId to InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
            ),
            items = mapOf(
                landmarksRootId to listOf(rootLm),
                clubsFolderId to listOf(clubLm),
            ),
            loaded = setOf(landmarksRootId, clubsFolderId, favId),
        )
        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(host.session, "_region", RegionInfo(name = "Ahern", access = 13, handle = 1L))
        setSessionFlow(host.session, "_inventory", inv)
        setSessionFlow(host.session, "_allLandmarks", ViewerSession.extractAllLandmarks(inv))
        setSessionFlow(host.session, "_favoriteLandmarks", emptyList<InventoryItem>())
        host.openPlacesDrawer(PlacesTab.LANDMARKS)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    val open by host.placesDrawerOpen.collectAsState()
                    if (open) {
                        PlacesDrawer(host = host, onDismiss = host::closePlacesDrawer)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // New folder button is displayed and meets 48dp touch target
        val _ = composeRule.onNodeWithTag("places_new_folder_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        // Subfolder row is collapsed initially -> child landmark hidden until expanded
        val clubsRow = composeRule.onNodeWithTag("places_landmark_folder_$clubsFolderId")
        val _ = clubsRow
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        composeRule.onNodeWithTag("places_landmark_row_${clubLm.id}").assertDoesNotExist()

        // Expand Clubs folder -> child landmark appears
        val _ = clubsRow.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = clubsRow.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        val _ = composeRule.onNodeWithTag("places_landmark_row_${clubLm.id}").assertIsDisplayed()

        // Entering search text switches to flat filtered mode with folder path subtitle
        composeRule.onNodeWithTag("places_landmarks_filter").performTextInput("Neon")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("places_landmark_folder_$clubsFolderId").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("places_landmark_row_${clubLm.id}").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_landmark_path_${clubLm.id}", useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun favoritesReorderButtonsUpdateFavoritesBarInRealTimeAndEnforce48DpTargets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val rootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val favA = InventoryItem(
            id = UUID.randomUUID(),
            parentId = favId,
            name = "Alpha Bay",
            assetType = ViewerSession.FT_LANDMARK,
            invType = ViewerSession.FT_LANDMARK,
            description = "Ahern (128, 128, 25)",
            assetId = UUID.randomUUID(),
        )
        val favB = InventoryItem(
            id = UUID.randomUUID(),
            parentId = favId,
            name = "Beta Harbor",
            assetType = ViewerSession.FT_LANDMARK,
            invType = ViewerSession.FT_LANDMARK,
            description = "Morris (64, 64, 30)",
            assetId = UUID.randomUUID(),
        )
        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                favId to InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
            ),
            items = mapOf(favId to listOf(favA, favB)),
            loaded = setOf(favId),
        )
        host.setShowFavoritesBar(true)
        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(host.session, "_inventory", inv)
        host.saveFavoriteLandmarkOrder(listOf(favA.id, favB.id))
        host.openPlacesDrawer(PlacesTab.FAVORITES)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(Modifier.fillMaxSize()) {
                    FavoritesBar(host = host)
                    val open by host.placesDrawerOpen.collectAsState()
                    if (open) {
                        PlacesDrawer(host = host, onDismiss = host::closePlacesDrawer)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(listOf(favA.id, favB.id), host.session.favoriteLandmarks.value.map { it.id })

        // Toggle Reorder mode on
        val _ = composeRule.onNodeWithTag("places_favorites_reorder_toggle")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Verify 48dp move up/down buttons appear and move Alpha Bay down
        val moveUpA = composeRule.onNodeWithTag("places_favorite_move_up_${favA.id}")
        val moveDownA = composeRule.onNodeWithTag("places_favorite_move_down_${favA.id}")
        val _ = moveUpA.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).assertIsNotEnabled()
        val _ = moveDownA.assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Live Favorites order updated immediately
        assertEquals(listOf(favB.id, favA.id), host.session.favoriteLandmarks.value.map { it.id })
    }

    @Test
    fun historyTabDisplaysSearchDateHeadersAndCopySlurlSaveAsLandmarkActions() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val now = System.currentTimeMillis()
        val todayEntry = TeleportHistoryEntry(
            regionName = "Ahern",
            regionHandle = 1L,
            x = 128f,
            y = 128f,
            z = 25f,
            timestampMs = now - 60_000L,
        )
        val earlierEntry = TeleportHistoryEntry(
            regionName = "Morris",
            regionHandle = 2L,
            x = 64f,
            y = 64f,
            z = 30f,
            timestampMs = now - 5L * 86_400_000L,
        )
        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        host.recentTeleportLocations.value = listOf(todayEntry, earlierEntry)
        host.openPlacesDrawer(PlacesTab.HISTORY)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    val open by host.placesDrawerOpen.collectAsState()
                    if (open) {
                        PlacesDrawer(host = host, onDismiss = host::closePlacesDrawer)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("places_history_search").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_history_section_today").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_history_section_earlier").assertIsDisplayed()

        // Copy SLurl & Save as Landmark buttons meet 48dp touch targets
        val todayRowKey = "${todayEntry.regionName}_${todayEntry.timestampMs}"
        val _ = composeRule.onNodeWithTag("places_history_copy_slurl_$todayRowKey")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("places_history_save_landmark_$todayRowKey")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        // Filtering narrows to matching region and hides non-matching section
        composeRule.onNodeWithTag("places_history_search").performTextInput("Morris")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("places_history_section_today").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("places_history_section_earlier").assertIsDisplayed()
    }

    @Test
    fun bookmarkHereDialogDisplaysDestinationFolderPickerExcludingTrashAndLibrary() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val rootId = UUID.randomUUID()
        val landmarksRootId = UUID.randomUUID()
        val clubsFolderId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val libraryRootId = UUID.randomUUID()
        val libraryLmId = UUID.randomUUID()

        val inv = InventoryState(
            rootId = rootId,
            libraryRootId = libraryRootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                landmarksRootId to InventoryFolder(landmarksRootId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
                clubsFolderId to InventoryFolder(clubsFolderId, landmarksRootId, "Clubs", -1, 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
                libraryRootId to InventoryFolder(libraryRootId, null, "Library", 8, 1),
                libraryLmId to InventoryFolder(libraryLmId, libraryRootId, "Library Landmarks", ViewerSession.FT_LANDMARK, 1),
            ),
            loaded = setOf(landmarksRootId, clubsFolderId),
        )
        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(host.session, "_region", RegionInfo(name = "Ahern", access = 13, handle = 1L))
        setSessionFlow(host.session, "_inventory", inv)
        host.openPlacesDrawer(PlacesTab.FAVORITES)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    val open by host.placesDrawerOpen.collectAsState()
                    if (open) {
                        PlacesDrawer(host = host, onDismiss = host::closePlacesDrawer)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Open Save Here dialog
        val _ = composeRule.onNodeWithTag("places_create_landmark_here")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        val selector = composeRule.onNodeWithTag("places_create_landmark_folder_selector")
        val _ = selector.assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = selector.performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        // Landmarks and Clubs appear; Trash and Library do not
        val _ = composeRule.onNodeWithTag("places_create_landmark_folder_option_$landmarksRootId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_create_landmark_folder_option_$clubsFolderId").assertIsDisplayed()
        composeRule.onNodeWithTag("places_create_landmark_folder_option_$trashId").assertDoesNotExist()
        composeRule.onNodeWithTag("places_create_landmark_folder_option_$libraryLmId").assertDoesNotExist()
    }

    @Test
    fun filteredEmptyLandmarksAndHistoryShowStateBlockRecoveryActionsAndClearButton() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val rootId = UUID.randomUUID()
        val landmarksRootId = UUID.randomUUID()
        val favId = UUID.randomUUID()
        val rootLm = InventoryItem(
            id = UUID.randomUUID(),
            parentId = landmarksRootId,
            name = "Home Loft",
            assetType = ViewerSession.FT_LANDMARK,
            invType = ViewerSession.FT_LANDMARK,
            description = "Morris (64, 64, 30)",
            assetId = UUID.randomUUID(),
        )
        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                landmarksRootId to InventoryFolder(landmarksRootId, rootId, "Landmarks", ViewerSession.FT_LANDMARK, 1),
                favId to InventoryFolder(favId, rootId, "Favorites", ViewerSession.FT_FAVORITES, 1),
            ),
            items = mapOf(landmarksRootId to listOf(rootLm)),
            loaded = setOf(landmarksRootId, favId),
        )
        val historyEntry = TeleportHistoryEntry(
            regionName = "Ahern",
            regionHandle = 1L,
            x = 128f,
            y = 128f,
            z = 25f,
            timestampMs = System.currentTimeMillis(),
        )
        setSessionFlow(host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(host.session, "_region", RegionInfo(name = "Ahern", access = 13, handle = 1L))
        setSessionFlow(host.session, "_inventory", inv)
        setSessionFlow(host.session, "_allLandmarks", ViewerSession.extractAllLandmarks(inv))
        setSessionFlow(host.session, "_favoriteLandmarks", emptyList<InventoryItem>())
        setSessionFlow(host.session, "_teleportHistory", TeleportHistoryState(recentLocations = listOf(historyEntry)))
        host.openPlacesDrawer(PlacesTab.LANDMARKS)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    val open by host.placesDrawerOpen.collectAsState()
                    if (open) {
                        PlacesDrawer(host = host, onDismiss = host::closePlacesDrawer)
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Filter landmarks to zero matches -> shows filtered copy, trailing clear icon >= 48dp, and Clear filter CTA
        composeRule.onNodeWithTag("places_landmarks_filter").performTextInput("NoSuchPlace")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("places_landmarks_empty_state").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("No landmarks match your filter.").assertIsDisplayed()
        composeRule.onNodeWithText("No landmarks loaded yet.", substring = true).assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("places_landmarks_filter_clear")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("linkpoint_state_block_primary_cta")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("places_landmark_row_${rootLm.id}").assertIsDisplayed()

        // Trailing clear button also clears landmarkFilter
        composeRule.onNodeWithTag("places_landmarks_filter").performTextInput("Nope")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("places_landmarks_filter_clear").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("places_landmark_row_${rootLm.id}").assertIsDisplayed()

        // History tab filtered empty -> Clear search CTA restores history entries
        val _ = composeRule.onNodeWithTag("places_tab_history").performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("places_history_search").performTextInput("MissingRegion")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("places_history_empty_state").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("No matching teleport history entries.").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("linkpoint_state_block_primary_cta")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("places_history_empty_state").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("places_history_section_today").assertIsDisplayed()
        val historyRowKey = "${historyEntry.regionName}_${historyEntry.timestampMs}"
        val _ = composeRule.onNodeWithTag("places_history_copy_slurl_$historyRowKey").assertIsDisplayed()
    }
}
