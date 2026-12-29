package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h2400dp", application = TestLinkpointApp::class)
class MoreHubNavigationComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun moreHubRendersCanonicalSectionsBalancedQuickTilesAndAllExposedRoutesWithTouchTargets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    MoreScreen(host = host)
                }
            }
        }

        val _ = composeRule.onNodeWithTag("more_item_my_profile").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("more_quick_tiles").assertIsDisplayed()

        val quickTileTags = listOf(
            "more_item_outfits",
            "more_item_grid_search",
            "more_item_places",
            "more_item_settings",
        )
        quickTileTags.forEach { tag ->
            val _ = composeRule.onNodeWithTag(tag).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }

        // Canonical taxonomy section headers rendered in order, with legacy headers removed.
        val canonicalHeaders = listOf("World and Assets", "Social and Grid", "System and Account")
        val headerTops = canonicalHeaders.map { title ->
            val _ = composeRule.onNodeWithTag("more_menu_list").performScrollToNode(hasText(title))
            val _ = composeRule.onNodeWithText(title).assertIsDisplayed()
            composeRule.onNodeWithText(title).getUnclippedBoundsInRoot().top
        }
        assertTrue(
            "Expected World and Assets above Social and Grid (tops=$headerTops)",
            headerTops[0] < headerTops[1],
        )
        assertTrue(
            "Expected Social and Grid above System and Account (tops=$headerTops)",
            headerTops[1] < headerTops[2],
        )
        composeRule.onNodeWithText("Avatar & Creation").assertDoesNotExist()
        composeRule.onNodeWithText("World & Social").assertDoesNotExist()
        composeRule.onNodeWithText("Viewer & System").assertDoesNotExist()

        val expectedSectionTags = listOf(
            // World and Assets
            "more_item_gestures",
            "more_item_asset_upload",
            "more_item_controls",
            "more_item_area_search",
            "more_item_parcel",
            "more_item_teleport",
            "more_item_destinations",
            "more_item_sound",
            "more_item_asset_blacklist",
            // Social and Grid
            "more_item_groups",
            "more_item_notices",
            "more_item_transactions",
            "more_item_blocked",
            "more_item_experiences",
            "more_item_calendar",
            "more_item_report_abuse",
            // System and Account
            "more_item_mcp_agent",
            "more_item_cache",
            "more_item_diagnostics",
            "more_item_help_grid_status",
            "more_item_offline_grid",
            "more_item_grid_console",
            "more_item_developer_settings",
        )
        expectedSectionTags.forEach { tag ->
            val _ = composeRule.onNodeWithTag("more_menu_list").performScrollToNode(hasTestTag(tag))
            val _ = composeRule.onNodeWithTag(tag).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }

        // Deduplicated routes (primary tab / hero card) and design-only Login remain omitted.
        val hiddenTags = listOf(
            "more_item_inventory",
            "more_item_profile",
            "more_item_login",
        )
        hiddenTags.forEach { tag ->
            composeRule.onNodeWithTag(tag).assertDoesNotExist()
        }
    }

    @Test
    fun tappingNewlyExposedMoreHubItemsRoutesToCorrespondingScreensAndPlacesTabs() {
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

        val subscreenRoutes = listOf(
            "more_item_cache" to "CACHE",
            "more_item_diagnostics" to "DIAGNOSTICS",
            "more_item_mcp_agent" to "MCP_AGENT",
            "more_item_offline_grid" to "OFFLINE_GRID",
            "more_item_grid_console" to "GRID_CONSOLE",
            "more_item_developer_settings" to "DEVELOPER_SETTINGS",
        )
        subscreenRoutes.forEach { (tag, expectedSubscreen) ->
            val _ = composeRule.onNodeWithTag("more_menu_list").performScrollToNode(hasTestTag(tag))
            val _ = composeRule.onNodeWithTag(tag).performClick()
            composeRule.waitForIdle()
            assertEquals("Expected tapping $tag to open $expectedSubscreen", expectedSubscreen, host.activeMoreSubscreen.value)
            val _ = composeRule.onNodeWithTag("more_back_button").assertIsDisplayed().performClick()
            composeRule.waitForIdle()
        }

        val _ = composeRule.onNodeWithTag("more_menu_list").performScrollToNode(hasTestTag("more_item_teleport"))
        val _ = composeRule.onNodeWithTag("more_item_teleport").performClick()
        composeRule.waitForIdle()
        assertTrue("Expected tapping more_item_teleport to open PlacesDrawer", host.placesDrawerOpen.value)
        assertEquals(PlacesTab.LANDMARKS, host.placesDrawerTab.value)
        composeRule.runOnUiThread { host.closePlacesDrawer() }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("more_menu_list").performScrollToNode(hasTestTag("more_item_destinations"))
        val _ = composeRule.onNodeWithTag("more_item_destinations").performClick()
        composeRule.waitForIdle()
        assertTrue("Expected tapping more_item_destinations to open PlacesDrawer", host.placesDrawerOpen.value)
        assertEquals(PlacesTab.DESTINATIONS, host.placesDrawerTab.value)
    }

    @Test
    fun pendingMoreNavigationStillResolvesHiddenMoreRoutesByEnumName() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.fillMaxSize()) {
                    MoreScreen(host = host)
                }
            }
        }

        val hiddenRoutes = listOf(
            "INVENTORY",
            "PROFILE",
            "CACHE",
            "MCP_AGENT",
            "DIAGNOSTICS",
            "OFFLINE_GRID",
            "GRID_CONSOLE",
        )
        hiddenRoutes.forEachIndexed { idx, routeName ->
            val token = 100L + idx
            composeRule.runOnUiThread {
                host.pendingMoreNavigation.value = token to routeName
            }
            composeRule.waitForIdle()
            assertEquals("Expected pendingMoreNavigation to open $routeName", routeName, host.activeMoreSubscreen.value)
            assertEquals("Expected pendingMoreNavigation token to be consumed for $routeName", null, host.pendingMoreNavigation.value)
            val _ = composeRule.onNodeWithTag("more_back_button").assertIsDisplayed()
        }
    }
}
