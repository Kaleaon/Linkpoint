package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h2000dp", application = TestLinkpointApp::class)
class MoreHubNavigationComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun moreHubRendersBalancedQuickTilesAndDeduplicatedSectionsWithTouchTargets() {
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

        val expectedSectionTags = listOf(
            "more_item_gestures",
            "more_item_asset_upload",
            "more_item_controls",
            "more_item_area_search",
            "more_item_notices",
            "more_item_parcel",
            "more_item_transactions",
            "more_item_sound",
            "more_item_blocked",
            "more_item_asset_blacklist",
            "more_item_calendar",
            "more_item_help_grid_status",
            "more_item_report_abuse",
        )
        expectedSectionTags.forEach { tag ->
            val _ = composeRule.onNodeWithTag(tag).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }

        val hiddenTags = listOf(
            "more_item_inventory",
            "more_item_profile",
            "more_item_teleport",
            "more_item_destinations",
            "more_item_cache",
            "more_item_mcp_agent",
            "more_item_diagnostics",
            "more_item_offline_grid",
            "more_item_grid_console",
        )
        hiddenTags.forEach { tag ->
            composeRule.onNodeWithTag(tag).assertDoesNotExist()
        }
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
