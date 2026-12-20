package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.DirLandResult
import app.linkpoint.core.model.DirPeopleResult
import app.linkpoint.core.model.DirPlaceResult
import app.linkpoint.core.model.GridSearchState
import app.linkpoint.core.model.GridSearchTab
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class GridSearchParcelTeleportComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun seedGridSearchState(session: ViewerSession, state: GridSearchState) {
        val field = ViewerSession::class.java.getDeclaredField("_gridSearch")
        field.isAccessible = true
        val flow = field.get(session) as MutableStateFlow<GridSearchState>
        flow.value = state
    }

    @Test
    fun searchResultCardRendersSecondaryTeleportButtonBesideInspectAndDispatchesCallbacks() {
        var inspectClicks = 0
        var teleportClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SearchResultCard(
                    title = "Caledon Oxbridge University",
                    subtitle = "Traffic: 4820",
                    actionLabel = "Inspect",
                    onAction = { inspectClicks++ },
                    secondaryActionLabel = "Teleport",
                    onSecondaryAction = { teleportClicks++ },
                    secondaryActionTestTag = "grid_search_place_row_teleport",
                )
            }
        }

        val inspectNode = composeRule.onNodeWithContentDescription("Inspect, Caledon Oxbridge University")
        val _ = inspectNode.assertIsDisplayed()
        val _ = inspectNode.assertHeightIsAtLeast(48.dp)
        val _ = inspectNode.assertIsEnabled()

        val teleportNode = composeRule.onNodeWithTag("grid_search_place_row_teleport")
        val _ = teleportNode.assertIsDisplayed()
        val _ = teleportNode.assertHeightIsAtLeast(48.dp)
        val _ = teleportNode.assertIsEnabled()
        val _ = teleportNode.assertContentDescriptionContains("Teleport", substring = true)
        val _ = teleportNode.assertContentDescriptionContains("Caledon Oxbridge University", substring = true)

        val _ = teleportNode.performClick()
        val _ = inspectNode.performClick()
        composeRule.waitForIdle()

        assertEquals(1, teleportClicks)
        assertEquals(1, inspectClicks)
    }

    @Test
    fun searchResultCardShowsInlineLoadingWhenSecondaryActionIsLoadingAndRespectsDisabledState() {
        var teleportClicks = 0
        composeRule.mainClock.autoAdvance = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), decorativeMotionAllowed = false) {
                SearchResultCard(
                    title = "Ahern Welcome Area",
                    subtitle = "Traffic: 3210",
                    actionLabel = "Inspect",
                    onAction = {},
                    secondaryActionLabel = "Teleport",
                    onSecondaryAction = { teleportClicks++ },
                    secondaryIsLoading = true,
                    secondaryActionTestTag = "grid_search_place_row_teleport",
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()

        val loadingNode = composeRule.onNodeWithTag("grid_search_result_loading")
        val _ = loadingNode.assertIsDisplayed()
        val _ = loadingNode.assertIsNotEnabled()
        val _ = loadingNode.assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("grid_search_place_row_teleport").assertDoesNotExist()
        assertEquals(0, teleportClicks)
    }

    @Test
    fun searchResultCardDisablesSecondaryButtonWhenSecondaryEnabledIsFalse() {
        var teleportClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                SearchResultCard(
                    title = "London City",
                    subtitle = "Traffic: 2940 · For Sale",
                    actionLabel = "Inspect",
                    onAction = {},
                    secondaryActionLabel = "Teleport",
                    onSecondaryAction = { teleportClicks++ },
                    secondaryEnabled = false,
                    secondaryActionTestTag = "grid_search_place_row_teleport",
                )
            }
        }

        val teleportNode = composeRule.onNodeWithTag("grid_search_place_row_teleport")
        val _ = teleportNode.assertIsDisplayed()
        val _ = teleportNode.assertIsNotEnabled()
        val _ = teleportNode.performClick()
        composeRule.waitForIdle()
        assertEquals(0, teleportClicks)
    }

    @Test
    fun gridSearchPlacesTabRendersRowTeleportButtonDisabledWhileDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(ConnectionState.DISCONNECTED, app.host.session.state.value)
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_SEARCH, "places")
        seedGridSearchState(
            app.host.session,
            GridSearchState(
                tab = GridSearchTab.PLACES,
                query = "Oxbridge",
                hasSearched = true,
                places = listOf(
                    DirPlaceResult(
                        parcelId = UUID.randomUUID(),
                        name = "Caledon Oxbridge University",
                        forSale = false,
                        auction = false,
                        dwell = 4820f,
                    ),
                ),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GridSearchScreen(app.host)
            }
        }

        val teleportBtn = composeRule.onNodeWithTag("grid_search_place_row_teleport")
        val _ = teleportBtn.assertIsDisplayed()
        val _ = teleportBtn.assertHeightIsAtLeast(48.dp)
        val _ = teleportBtn.assertIsNotEnabled()
        val _ = teleportBtn.assertContentDescriptionContains("Caledon Oxbridge University", substring = true)
    }

    @Test
    fun gridSearchLandSalesTabRendersRowTeleportButtonDisabledWhileDisconnected() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(ConnectionState.DISCONNECTED, app.host.session.state.value)
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_SEARCH, "land_sales")
        seedGridSearchState(
            app.host.session,
            GridSearchState(
                tab = GridSearchTab.LAND_SALES,
                query = "",
                hasSearched = true,
                landSales = listOf(
                    DirLandResult(
                        parcelId = UUID.randomUUID(),
                        name = "Bay City Fairgrounds",
                        auction = true,
                        forSale = true,
                        salePrice = 12500,
                        actualArea = 1024,
                    ),
                ),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GridSearchScreen(app.host)
            }
        }

        val teleportBtn = composeRule.onNodeWithTag("grid_search_land_row_teleport")
        val _ = teleportBtn.assertIsDisplayed()
        val _ = teleportBtn.assertHeightIsAtLeast(48.dp)
        val _ = teleportBtn.assertIsNotEnabled()
        val _ = teleportBtn.assertContentDescriptionContains("Bay City Fairgrounds", substring = true)
    }

    @Test
    fun gridSearchPeopleTabDoesNotRenderParcelRowTeleportButtons() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_SEARCH, "people")
        seedGridSearchState(
            app.host.session,
            GridSearchState(
                tab = GridSearchTab.PEOPLE,
                query = "Linden",
                hasSearched = true,
                people = listOf(
                    DirPeopleResult(
                        agentId = UUID.randomUUID(),
                        firstName = "Governor",
                        lastName = "Linden",
                        online = true,
                    ),
                ),
            ),
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                GridSearchScreen(app.host)
            }
        }

        composeRule.onNodeWithTag("grid_search_place_row_teleport").assertDoesNotExist()
        composeRule.onNodeWithTag("grid_search_land_row_teleport").assertDoesNotExist()
    }
}
