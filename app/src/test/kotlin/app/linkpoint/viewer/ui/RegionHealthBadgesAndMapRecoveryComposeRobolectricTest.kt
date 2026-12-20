package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.MapTiles
import app.linkpoint.core.tools.ResolvedLandmark
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LocalReduceMotionPreference
import app.linkpoint.viewer.ui.components.RegionHealthBadge
import app.linkpoint.viewer.ui.components.SearchableTeleportHistoryDropdown
import app.linkpoint.viewer.ui.crystal.TeleportModalSheet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi", application = TestLinkpointApp::class)
class RegionHealthBadgesAndMapRecoveryComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun block(x: Int, y: Int, name: String, access: Int): MapBlockInfo = MapBlockInfo(
        x = x,
        y = y,
        name = name,
        access = access,
        regionFlags = 0L,
        waterHeight = 20,
        agents = 3,
        mapImageId = Messages.NULL_UUID,
    )

    @Test
    fun regionHealthBadgeRendersOnlineOfflineAndOmitsUnknown() {
        val now = System.currentTimeMillis()
        val stale = now - MapTiles.REGION_HEALTH_FRESHNESS_MS - 1_000L

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column {
                    RegionHealthBadge(
                        block = block(1000, 1000, "Ahern", access = 13),
                        fetchedAtMs = now,
                        nowMs = now,
                        testTag = "badge_online",
                    )
                    RegionHealthBadge(
                        block = block(1001, 1000, "DownSim", access = 254),
                        fetchedAtMs = now,
                        nowMs = now,
                        testTag = "badge_offline",
                    )
                    RegionHealthBadge(
                        block = block(1002, 1000, "StaleSim", access = 13),
                        fetchedAtMs = stale,
                        nowMs = now,
                        testTag = "badge_stale",
                    )
                    RegionHealthBadge(
                        block = null,
                        fetchedAtMs = now,
                        nowMs = now,
                        testTag = "badge_missing",
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("badge_online")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Online")))
        val _ = composeRule.onNodeWithTag("badge_offline")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Offline")))
        composeRule.onNodeWithTag("badge_stale").assertDoesNotExist()
        composeRule.onNodeWithTag("badge_missing").assertDoesNotExist()
    }

    @Test
    fun placesLandmarkRowAndHistoryRowRenderSharedRegionHealthBadgeOnlyWhenKnown() {
        val folderId = UUID.randomUUID()
        val onlineItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = folderId,
            name = "Ahern Plaza",
            assetType = 3,
            invType = 3,
            description = "Central hub",
            assetId = UUID.randomUUID(),
        )
        val offlineItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = folderId,
            name = "Down Sandbox",
            assetType = 3,
            invType = 3,
            description = "Offline region",
            assetId = UUID.randomUUID(),
        )
        val unknownItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = folderId,
            name = "Unknown Spot",
            assetType = 3,
            invType = 3,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val onlineHistory = TeleportHistoryEntry(
            regionName = "Ahern",
            regionHandle = MapTiles.regionHandle(1000, 1000),
            x = 128f,
            y = 128f,
            z = 25f,
            timestampMs = 1001L,
        )
        val offlineHistory = TeleportHistoryEntry(
            regionName = "DownSim",
            regionHandle = MapTiles.regionHandle(1001, 1000),
            x = 64f,
            y = 64f,
            z = 25f,
            timestampMs = 1002L,
        )
        val unknownHistory = TeleportHistoryEntry(
            regionName = "FarSim",
            regionHandle = MapTiles.regionHandle(1002, 1000),
            x = 32f,
            y = 32f,
            z = 25f,
            timestampMs = 1003L,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column {
                    PlacesLandmarkRow(
                        item = onlineItem,
                        isPinned = true,
                        canTeleport = true,
                        canTogglePin = true,
                        canEdit = false,
                        canDelete = false,
                        onTeleport = {},
                        onTogglePin = {},
                        onCopySlurl = {},
                        onShareSlurl = {},
                        onPreviewOnMap = {},
                        onEdit = {},
                        onDelete = {},
                        regionHealth = MapTiles.RegionHealth.ONLINE,
                    )
                    PlacesLandmarkRow(
                        item = offlineItem,
                        isPinned = false,
                        canTeleport = true,
                        canTogglePin = true,
                        canEdit = false,
                        canDelete = false,
                        onTeleport = {},
                        onTogglePin = {},
                        onCopySlurl = {},
                        onShareSlurl = {},
                        onPreviewOnMap = {},
                        onEdit = {},
                        onDelete = {},
                        regionHealth = MapTiles.RegionHealth.OFFLINE,
                    )
                    PlacesLandmarkRow(
                        item = unknownItem,
                        isPinned = false,
                        canTeleport = true,
                        canTogglePin = true,
                        canEdit = false,
                        canDelete = false,
                        onTeleport = {},
                        onTogglePin = {},
                        onCopySlurl = {},
                        onShareSlurl = {},
                        onPreviewOnMap = {},
                        onEdit = {},
                        onDelete = {},
                        regionHealth = MapTiles.RegionHealth.UNKNOWN,
                    )
                    PlacesHistoryRow(
                        entry = onlineHistory,
                        canTeleport = true,
                        onTeleport = {},
                        onPreviewOnMap = {},
                        onShowQr = {},
                        regionHealth = MapTiles.RegionHealth.ONLINE,
                    )
                    PlacesHistoryRow(
                        entry = offlineHistory,
                        canTeleport = true,
                        onTeleport = {},
                        onPreviewOnMap = {},
                        onShowQr = {},
                        regionHealth = MapTiles.RegionHealth.OFFLINE,
                    )
                    PlacesHistoryRow(
                        entry = unknownHistory,
                        canTeleport = true,
                        onTeleport = {},
                        onPreviewOnMap = {},
                        onShowQr = {},
                        regionHealth = MapTiles.RegionHealth.UNKNOWN,
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("places_landmark_health_${onlineItem.id}", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Online")))
        val _ = composeRule.onNodeWithTag("places_landmark_health_${offlineItem.id}", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Offline")))
        composeRule.onNodeWithTag("places_landmark_health_${unknownItem.id}", useUnmergedTree = true).assertDoesNotExist()

        val _ = composeRule.onNodeWithTag("places_history_health_Ahern_1001", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Online")))
        val _ = composeRule.onNodeWithTag("places_history_health_DownSim_1002", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Offline")))
        composeRule.onNodeWithTag("places_history_health_FarSim_1003", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun worldMapLandmarksPanelRendersBadgesFromFreshMapBlocksAndOmitsUnknown() {
        val now = System.currentTimeMillis()
        val onlineId = UUID.randomUUID()
        val offlineId = UUID.randomUUID()
        val unresolvedId = UUID.randomUUID()

        val landmarks = listOf(
            ResolvedLandmark(
                itemId = onlineId,
                assetId = UUID.randomUUID(),
                name = "Online Landmark",
                description = "",
                isFavorite = true,
                regionHandle = MapTiles.regionHandle(1000, 1000),
                regionName = "Ahern",
                gridX = 1000,
                gridY = 1000,
                status = ResolvedLandmark.Status.RESOLVED,
            ),
            ResolvedLandmark(
                itemId = offlineId,
                assetId = UUID.randomUUID(),
                name = "Offline Landmark",
                description = "",
                isFavorite = false,
                regionHandle = MapTiles.regionHandle(1001, 1000),
                regionName = "DownSim",
                gridX = 1001,
                gridY = 1000,
                status = ResolvedLandmark.Status.RESOLVED,
            ),
            ResolvedLandmark(
                itemId = unresolvedId,
                assetId = UUID.randomUUID(),
                name = "Pending Landmark",
                description = "",
                isFavorite = false,
                status = ResolvedLandmark.Status.PENDING,
            ),
        )
        val mapBlocks = mapOf(
            (1000 to 1000) to block(1000, 1000, "Ahern", access = 13),
            (1001 to 1000) to block(1001, 1000, "DownSim", access = 254),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMapLandmarksPanel(
                    landmarks = landmarks,
                    onLocateLandmark = {},
                    onTeleportLandmark = {},
                    onRefreshLandmarks = {},
                    mapBlocks = mapBlocks,
                    mapBlocksFetchedAtMs = now,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_map_landmark_health_$onlineId")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Online")))
        val _ = composeRule.onNodeWithTag("world_map_landmark_health_$offlineId")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Offline")))
        composeRule.onNodeWithTag("world_map_landmark_health_$unresolvedId").assertDoesNotExist()
    }

    @Test
    fun teleportHistoryDropdownRendersSharedRegionHealthBadge() {
        val now = System.currentTimeMillis()
        val entries = listOf(
            TeleportHistoryEntry(
                regionName = "Ahern",
                regionHandle = MapTiles.regionHandle(1000, 1000),
                x = 128f,
                y = 128f,
                z = 30f,
                timestampMs = now - 5_000L,
            ),
        )
        val mapBlocks = mapOf(
            (1000 to 1000) to block(1000, 1000, "Ahern", access = 254),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SearchableTeleportHistoryDropdown(
                    entries = entries,
                    onSelectEntry = {},
                    expanded = true,
                    mapBlocks = mapBlocks,
                    mapBlocksFetchedAtMs = now,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("teleport_region_health_badge", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf("Offline")))
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun mapScreenPreSessionTeleportExceptionOpensTeleportModalSheetRecovery() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        session.cancelTeleportSession()

        val stateField = session.javaClass.getDeclaredField("_state").apply { isAccessible = true }
        (stateField.get(session) as MutableStateFlow<ConnectionState>).value = ConnectionState.CONNECTED

        var disconnectedCallbackInvoked = false
        composeRule.setContent {
            CompositionLocalProvider(LocalReduceMotionPreference provides true) {
                LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.CYBERPUNK) {
                    Box(Modifier.fillMaxSize()) {
                        TeleportModalSheet(session = session)
                    }
                }
            }
        }

        runBlocking {
            handleMapTeleportRequest(
                session = session,
                dest = SlurlDestination(region = "Morris", x = 128, y = 128, z = 30),
                disconnectedMessage = "Disconnected",
                fallbackErrorMessage = "Teleport failed",
                onDisconnected = { disconnectedCallbackInvoked = true },
                performTeleport = { throw java.io.IOException("Region lookup service unavailable") },
            )
        }
        composeRule.waitForIdle()

        assertFalse("Pre-session IO error must not route through disconnected snackbar", disconnectedCallbackInvoked)
        val tpState = session.teleportSession.value
        assertNotNull("Pre-session teleport error must populate teleportSession for recovery", tpState)
        assertEquals(TeleportPhase.FAILED, tpState?.phase)
        assertEquals("Morris", tpState?.destination)
        assertEquals("Teleport failed", tpState?.error)

        val _ = composeRule.onNodeWithTag("teleport_status_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Retry").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Home").assertIsDisplayed()
    }

    @Test
    fun teleportHistoryDropdownClearAllShowsUndoSnackbarAndRespectsGridSwitch() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val agniEntry = TeleportHistoryEntry(
            regionName = "Ahern",
            regionHandle = MapTiles.regionHandle(1000, 1000),
            x = 128f,
            y = 128f,
            z = 30f,
            timestampMs = 5_000L,
        )
        val aditiEntry = TeleportHistoryEntry(
            regionName = "Morris",
            regionHandle = MapTiles.regionHandle(1001, 1000),
            x = 64f,
            y = 64f,
            z = 25f,
            timestampMs = 6_000L,
        )
        host.prefs.saveRecentTeleportLocations(Grid.AGNI.key, listOf(agniEntry))
        host.prefs.saveRecentTeleportLocations(Grid.ADITI.key, listOf(aditiEntry))
        host.selectActiveGrid(Grid.AGNI.key)

        composeRule.setContent {
            val snack = remember { SnackbarHostState() }
            val ctx = LocalContext.current
            val recentLocations by host.recentTeleportLocations.collectAsState()
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    SearchableTeleportHistoryDropdown(
                        entries = recentLocations,
                        onSelectEntry = {},
                        onClearHistory = { clearRecentTeleportHistoryWithUndo(host, ctx, snack) },
                        expanded = true,
                    )
                    LinkpointSnackbarHost(
                        hostState = snack,
                        modifier = Modifier.align(Alignment.BottomCenter),
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("teleport_history_clear_all").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<TeleportHistoryEntry>(), host.recentTeleportLocations.value)
        val _ = composeRule.onNodeWithTag("undo_snackbar_action").assertIsDisplayed()

        // Switch active grid before tapping Undo: restoring Agni must not clobber Aditi's active list.
        host.selectActiveGrid(Grid.ADITI.key)
        composeRule.waitForIdle()
        assertEquals(listOf("Morris"), host.recentTeleportLocations.value.map { it.regionName })

        val _ = composeRule.onNodeWithTag("undo_snackbar_action").performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("Morris"), host.recentTeleportLocations.value.map { it.regionName })
        assertEquals(
            listOf("Ahern"),
            host.prefs.loadRecentTeleportLocations(Grid.AGNI.key).map { it.regionName },
        )
    }
}
