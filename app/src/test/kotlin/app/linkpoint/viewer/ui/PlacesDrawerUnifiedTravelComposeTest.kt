package app.linkpoint.viewer.ui

import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LinkpointSnackbarHost
import app.linkpoint.viewer.ui.components.LocalSnackbarHostState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi", application = TestLinkpointApp::class)
class PlacesDrawerUnifiedTravelComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    /**
     * [ViewerHost.selectActiveGrid] switches grid caches asynchronously on
     * IO; when the cache namespace actually changes, that switch's
     * main-thread teardown (`clearSessionTransientState`) closes the Places
     * drawer. Opening the drawer before the switch settles therefore races
     * the teardown, which can dismiss a just-opened drawer (the drawer node
     * then never displays). Wait for the tracked grid-cache jobs to finish
     * before opening/asserting. The switch teardown runs via
     * `withContext(Dispatchers.Main)` (`withStreamingCacheResetLocked`), and
     * this class runs on Robolectric's paused looper, so [composeRule.waitUntil]
     * alone never executes it -- the tracked job then never completes and the
     * wait times out. Pump the main looper inside the wait condition, the same
     * pattern VideoOverlayCacheResetComposeRobolectricTest uses for the same
     * Main-posted cache-reset teardown.
     */
    private fun selectGridAndAwaitCacheIdle(host: ViewerHost, gridKey: String) {
        host.selectActiveGrid(gridKey)
        val idle = CompletableDeferred<Unit>()
        val _ = CoroutineScope(Dispatchers.IO).launch {
            host.awaitGridCacheIdle()
            idle.complete(Unit)
        }
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            idle.isCompleted
        }
    }

    @Test
    fun placesDrawerRendersQuickTeleportBarAndAllFourTabsAndHandlesBlankGridFallback() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        selectGridAndAwaitCacheIdle(host, Grid.LOCAL.key)
        host.openPlacesDrawer(PlacesTab.FAVORITES)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    val open by host.placesDrawerOpen.collectAsState()
                    if (open) {
                        PlacesDrawer(
                            host = host,
                            onDismiss = host::closePlacesDrawer,
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("places_drawer").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_slurl_input").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_slurl_go_button").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_tab_favorites").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_tab_landmarks").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_tab_history").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_tab_destinations").assertIsDisplayed()
        // No teleport history -> Back/Forward row hidden
        composeRule.onNodeWithTag("places_tp_back_forward_row").assertDoesNotExist()
        // Disconnected -> Teleport button stays disabled even after entering SLURL
        composeRule.onNodeWithTag("places_slurl_input").performTextInput("Ahern/128/128/25")
        val _ = composeRule.onNodeWithTag("places_slurl_go_button").assertIsNotEnabled()

        // Tap Destinations on blank-URL grid -> inline empty-grid fallback with Grid Search & SLURL focus
        val _ = composeRule.onNodeWithTag("places_tab_destinations")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("places_destinations_empty_state").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_destinations_empty_open_search").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_destinations_empty_focus_slurl").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_destinations_empty_focus_slurl")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()
        assertTrue("Focusing SLURL must keep PlacesDrawer open", host.placesDrawerOpen.value)
    }

    @Test
    fun openPlacesDrawerWithInitialTabSelectsRequestedTabAndExpandWidensInline() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        selectGridAndAwaitCacheIdle(host, Grid.AGNI.key)
        host.openPlacesDrawer(PlacesTab.DESTINATIONS)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    val open by host.placesDrawerOpen.collectAsState()
                    if (open) {
                        PlacesDrawer(
                            host = host,
                            onDismiss = host::closePlacesDrawer,
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("places_destinations_pane").assertIsDisplayed()
        val initialBounds = composeRule.onNodeWithTag("places_drawer").getUnclippedBoundsInRoot()
        val _ = composeRule.onNodeWithTag("places_destinations_open_fullscreen")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertTrue("Expanding Destinations inline must keep PlacesDrawer open", host.placesDrawerOpen.value)
        val _ = composeRule.onNodeWithTag("places_destinations_pane").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("places_drawer").assertWidthIsAtLeast(initialBounds.width + 1.dp)
    }

    @Test
    fun moreHubShowsPlacesTeleportAndDestinationsAndRoutesAllToPlacesDrawer() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.closePlacesDrawer()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    MoreScreen(host = host)
                    val drawerOpen by host.placesDrawerOpen.collectAsState()
                    if (drawerOpen) {
                        PlacesDrawer(
                            host = host,
                            onDismiss = host::closePlacesDrawer,
                        )
                    }
                }
            }
        }

        val _ = composeRule
            .onNodeWithTag("more_menu_list")
            .performScrollToNode(hasTestTag("more_item_places"))
        val _ = composeRule.onNodeWithTag("more_item_places").assertIsDisplayed()

        // Tapping consolidated Places opens PlacesDrawer on Favorites
        val _ = composeRule.onNodeWithTag("more_item_places").performClick()
        composeRule.waitForIdle()
        assertTrue(host.placesDrawerOpen.value)
        assertEquals(PlacesTab.FAVORITES, host.placesDrawerTab.value)
        val _ = composeRule.onNodeWithTag("places_drawer").assertIsDisplayed()

        // Close drawer and verify clean return to More
        val _ = composeRule.onNodeWithContentDescription("Close Places").performClick()
        composeRule.waitForIdle()
        assertFalse(host.placesDrawerOpen.value)

        // Tapping Teleport in World and Assets opens PlacesDrawer on Landmarks
        val _ = composeRule
            .onNodeWithTag("more_menu_list")
            .performScrollToNode(hasTestTag("more_item_teleport"))
        val _ = composeRule.onNodeWithTag("more_item_teleport").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(host.placesDrawerOpen.value)
        assertEquals(PlacesTab.LANDMARKS, host.placesDrawerTab.value)
        val _ = composeRule.onNodeWithContentDescription("Close Places").performClick()
        composeRule.waitForIdle()
        assertFalse(host.placesDrawerOpen.value)

        // Tapping Destinations in World and Assets opens PlacesDrawer on Destinations
        val _ = composeRule
            .onNodeWithTag("more_menu_list")
            .performScrollToNode(hasTestTag("more_item_destinations"))
        val _ = composeRule.onNodeWithTag("more_item_destinations").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue(host.placesDrawerOpen.value)
        assertEquals(PlacesTab.DESTINATIONS, host.placesDrawerTab.value)
        val _ = composeRule.onNodeWithContentDescription("Close Places").performClick()
        composeRule.waitForIdle()
        assertFalse(host.placesDrawerOpen.value)

        // Legacy programmatic navigation to TELEPORT opens PlacesDrawer on LANDMARKS with clean back stack
        composeRule.runOnUiThread {
            host.pendingMoreNavigation.value = 101L to "TELEPORT"
        }
        composeRule.waitForIdle()
        assertTrue(host.placesDrawerOpen.value)
        assertEquals(PlacesTab.LANDMARKS, host.placesDrawerTab.value)
        composeRule.onNodeWithTag("more_back_button").assertDoesNotExist()

        val _ = composeRule.onNodeWithContentDescription("Close Places").performClick()
        composeRule.waitForIdle()

        // Legacy programmatic navigation to DESTINATIONS opens PlacesDrawer on DESTINATIONS with clean back stack
        composeRule.runOnUiThread {
            host.pendingMoreNavigation.value = 102L to "DESTINATIONS"
        }
        composeRule.waitForIdle()
        assertTrue(host.placesDrawerOpen.value)
        assertEquals(PlacesTab.DESTINATIONS, host.placesDrawerTab.value)
        composeRule.onNodeWithTag("more_back_button").assertDoesNotExist()
    }

    @Test
    fun placesDrawerClearHistoryShowsUndoSnackbarAndRestoresMergedHistory() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        selectGridAndAwaitCacheIdle(host, Grid.AGNI.key)
        val initialEntries = listOf(
            TeleportHistoryEntry(
                regionName = "Ahern",
                regionHandle = 0L,
                x = 128f,
                y = 128f,
                z = 25f,
                timestampMs = 1_000L,
            ),
            TeleportHistoryEntry(
                regionName = "Morris",
                regionHandle = 0L,
                x = 64f,
                y = 96f,
                z = 30f,
                timestampMs = 2_000L,
            ),
        )
        host.prefs.saveRecentTeleportLocations(Grid.AGNI.key, initialEntries)
        selectGridAndAwaitCacheIdle(host, Grid.AGNI.key)
        host.openPlacesDrawer(PlacesTab.HISTORY)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    PlacesDrawer(
                        host = host,
                        onDismiss = host::closePlacesDrawer,
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("places_clear_history").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        assertTrue("Clearing history must empty recentTeleportLocations", host.recentTeleportLocations.value.isEmpty())
        val _ = composeRule.onNodeWithTag("undo_snackbar_action").assertIsDisplayed()

        // A new teleport is saved during the 5-second Undo window.
        host.saveLandmarkDestination(SlurlDestination(region = "Sandia", x = 100, y = 100, z = 25))
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("undo_snackbar_action").performClick()
        composeRule.waitForIdle()

        val restoredRegions = host.recentTeleportLocations.value.map { it.regionName }.toSet()
        assertEquals(setOf("Sandia", "Ahern", "Morris"), restoredRegions)
        assertEquals(
            setOf("Sandia", "Ahern", "Morris"),
            host.prefs.loadRecentTeleportLocations(Grid.AGNI.key).map { it.regionName }.toSet(),
        )
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun notificationCenterClearReadDisablesWhenNoClearableItemsAndUndoesAfterDrawerDismiss() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val notificationsField = host.session.javaClass.getDeclaredField("_notifications").apply { isAccessible = true }
        val notificationsFlow = notificationsField.get(host.session) as MutableStateFlow<List<NotificationRecord>>
        notificationsFlow.value = emptyList()

        val unreadRecord = NotificationRecord(
            id = "notif_unread",
            category = NotificationCategory.ALERTS,
            kind = NotificationKind.SIMULATOR_ALERT,
            title = "Unread Alert",
            body = "Still unread",
            timestampMs = 2_000L,
            status = NotificationStatus.UNREAD,
        )
        val readRecord = NotificationRecord(
            id = "notif_read",
            category = NotificationCategory.ALERTS,
            kind = NotificationKind.SIMULATOR_ALERT,
            title = "Read Alert",
            body = "Already read",
            timestampMs = 1_000L,
            status = NotificationStatus.READ,
        )

        var drawerOpen by mutableStateOf(true)
        composeRule.setContent {
            val hostSnack = remember { SnackbarHostState() }
            CompositionLocalProvider(LocalSnackbarHostState provides hostSnack) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    Box(Modifier.fillMaxSize()) {
                        LinkpointSnackbarHost(
                            hostState = hostSnack,
                            modifier = Modifier.align(Alignment.BottomCenter),
                        )
                        if (drawerOpen) {
                            NotificationCenterDrawer(
                                host = host,
                                onDismiss = { drawerOpen = false },
                            )
                        }
                    }
                }
            }
        }

        // Empty list -> Clear Read disabled
        val _ = composeRule.onNodeWithTag("notification_clear_read").assertIsDisplayed().assertIsNotEnabled()

        // Only UNREAD items -> Clear Read still disabled
        composeRule.runOnUiThread {
            notificationsFlow.value = listOf(unreadRecord)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("notification_clear_read").assertIsNotEnabled()

        // Adding a READ item -> Clear Read becomes enabled
        composeRule.runOnUiThread {
            notificationsFlow.value = listOf(unreadRecord, readRecord)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("notification_clear_read").assertIsEnabled().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("notif_unread"), host.session.notifications.value.map { it.id })
        assertTrue(
            "Undo snackbar must appear after clearing read notifications",
            composeRule.onAllNodesWithTag("undo_snackbar_action").fetchSemanticsNodes().isNotEmpty(),
        )

        // Dismissing the drawer during the 5-second window keeps the Undo snackbar active on the shell host
        composeRule.runOnUiThread { drawerOpen = false }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("notification_center_drawer").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("undo_snackbar_action").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("notif_unread", "notif_read"), host.session.notifications.value.map { it.id })
    }
}
