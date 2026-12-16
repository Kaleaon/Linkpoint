package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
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
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp-xhdpi", application = TestLinkpointApp::class)
class PlacesDrawerUnifiedTravelComposeTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun placesDrawerRendersQuickTeleportBarAndAllFourTabsAndHandlesBlankGridFallback() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.prefs.gridKey = Grid.LOCAL.key
        host.refreshActiveGrid()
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
        host.prefs.gridKey = Grid.AGNI.key
        host.refreshActiveGrid()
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
    fun moreWorldAndSocialShowsSinglePlacesEntryAndRoutesLegacyTeleportAndDestinationsToPlacesDrawer() {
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
        composeRule.onNodeWithTag("more_item_teleport").assertDoesNotExist()
        composeRule.onNodeWithTag("more_item_destinations").assertDoesNotExist()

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
}
