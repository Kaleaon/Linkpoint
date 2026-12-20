package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h800dp", application = TestLinkpointApp::class)
class PortraitRadarAndSaveableTabsRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(session: ViewerSession, fieldName: String, value: T) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        val flow = field.get(session) as MutableStateFlow<T>
        flow.value = value
    }

    @Test
    @Config(qualifiers = "w360dp-h600dp")
    fun portraitViewport360x600CapsPlotShowsSingleRowChipsToggleAndMultipleRows() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        setSessionFlow(app.host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(app.host.session, "_agentPosition", Vec3(128f, 128f, 25f))
        val avatars = (1..6).map { idx ->
            NearbyAvatar(
                id = UUID(0L, 9100L + idx),
                name = "Resident $idx",
                x = 128 + idx * 3,
                y = 128,
                z = 25,
                distance = (idx * 3).toDouble(),
            )
        }
        setSessionFlow(app.host.session, "_nearby", avatars)
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_RADAR, "avatar")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(360.dp).height(600.dp)) {
                    RadarScreen(app.host)
                }
            }
        }
        composeRule.waitForIdle()

        val plotBounds = composeRule.onNodeWithTag("radar_portrait_plot_container").getUnclippedBoundsInRoot()
        assertTrue(
            "Portrait radar plot height (${plotBounds.height}) must be capped to <= 180.dp",
            plotBounds.height <= 181.dp,
        )

        val chipStripBounds = composeRule.onNodeWithTag("radar_filter_chip_strip").getUnclippedBoundsInRoot()
        assertTrue(
            "Portrait filter strip must stay single-row (was ${chipStripBounds.height})",
            chipStripBounds.height <= 64.dp,
        )

        val visibleRows = avatars.count { av ->
            runCatching {
                val bounds = composeRule.onNodeWithTag("radar_row_${av.id}").getUnclippedBoundsInRoot()
                bounds.top < 600.dp && bounds.height > 0.dp
            }.getOrDefault(false)
        }
        assertTrue(
            "360x600dp portrait radar should display at least 3 nearby rows (displayed $visibleRows, plot=${plotBounds.height}, chips=${chipStripBounds.height})",
            visibleRows >= 3,
        )

        val toggleBtn = composeRule.onNodeWithTag("radar_portrait_plot_toggle")
        val _ = toggleBtn.assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("radar_portrait_plot_container").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("radar_portrait_collapsed_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_nearest_readout").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("nearest 3m", substring = true).assertIsDisplayed()

        val _ = composeRule.onNodeWithTag("radar_portrait_plot_toggle")
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("radar_portrait_plot_container").assertIsDisplayed()
        composeRule.onNodeWithTag("radar_portrait_collapsed_bar").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w360dp-h300dp")
    fun portraitViewport360x300AutoCollapsesPlotAndKeepsMatchingRowsVisible() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val targetId = UUID(0L, 9201L)
        val otherId = UUID(0L, 9202L)
        setSessionFlow(app.host.session, "_state", ConnectionState.CONNECTED)
        setSessionFlow(app.host.session, "_agentPosition", Vec3(128f, 128f, 25f))
        setSessionFlow(
            app.host.session,
            "_nearby",
            listOf(
                NearbyAvatar(targetId, "Elena Frost", x = 134, y = 128, z = 25, distance = 6.0),
                NearbyAvatar(otherId, "Marcus Vale", x = 148, y = 128, z = 25, distance = 20.0),
            ),
        )
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_RADAR, "avatar")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(360.dp).height(300.dp)) {
                    RadarScreen(app.host)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("radar_portrait_plot_container").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("radar_portrait_collapsed_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("radar_nearest_readout").assertIsDisplayed()

        composeRule.onNodeWithTag("radar_search_input").performTextInput("elena")
        composeRule.waitForIdle()

        val rowBounds = composeRule.onNodeWithTag("radar_row_$targetId").getUnclippedBoundsInRoot()
        assertTrue(
            "Matching nearby row must have non-zero visible height above 300dp keyboard viewport (bounds=$rowBounds)",
            rowBounds.height > 0.dp && rowBounds.top < 300.dp,
        )
    }

    @Test
    @Config(qualifiers = "w411dp-h900dp")
    fun peopleHubTabSwitchingPreservesRadarAndGroupsStateWhileModeSwitchStillResetsRadar() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val mayaId = UUID(0L, 9301L)
        val liamId = UUID(0L, 9302L)
        val skyId = UUID(0L, 9303L)
        val alphaGroupId = UUID.fromString("40000000-0000-0000-0000-000000000001")
        val betaGroupId = UUID.fromString("40000000-0000-0000-0000-000000000002")

        setSessionFlow(app.host.session, "_agentPosition", Vec3(128f, 128f, 25f))
        setSessionFlow(
            app.host.session,
            "_friends",
            listOf(
                Friend(id = mayaId, name = "Maya Vance", online = true, rightsGiven = 0, rightsHas = 0),
                Friend(id = liamId, name = "Liam Brooks", online = true, rightsGiven = 0, rightsHas = 0),
            ),
        )
        setSessionFlow(
            app.host.session,
            "_nearby",
            listOf(
                NearbyAvatar(mayaId, "Maya Vance", x = 132, y = 128, z = 25, distance = 4.0),
                NearbyAvatar(skyId, "Sky Walker", x = 138, y = 128, z = 25, distance = 10.0),
                NearbyAvatar(liamId, "Liam Brooks", x = 160, y = 128, z = 25, distance = 32.0),
            ),
        )
        setSessionFlow(
            app.host.session,
            "_groups",
            listOf(
                GroupInfo(alphaGroupId, "Alpha Builders", acceptNotices = true),
                GroupInfo(betaGroupId, "Beta Explorers", acceptNotices = true),
            ),
        )
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_RADAR, "avatar")
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "groups")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(411.dp).height(900.dp)) {
                    PeopleHubScreen(app.host)
                }
            }
        }
        composeRule.waitForIdle()

        // Switch to Nearby tab and apply search, Friends filter, and Name sort.
        val _ = composeRule.onNodeWithTag("people_hub_tab_nearby").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("radar_search_input").performTextInput("liam")
        val _ = composeRule.onNodeWithTag("radar_filter_friends").performClick()
        val _ = composeRule.onNodeWithTag("radar_filter_chip_strip")
            .performScrollToNode(hasTestTag("radar_sort_chip"))
        val _ = composeRule.onNodeWithTag("radar_sort_chip").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_sort_option_name").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("radar_census_header").assertTextContains("1 of 3", substring = true)
        val _ = composeRule.onNodeWithTag("radar_row_$liamId").assertIsDisplayed()

        // Switch to Groups tab and apply search query + sort mode.
        val _ = composeRule.onNodeWithTag("people_hub_tab_groups").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("groups_search_input").performTextInput("beta")
        val _ = composeRule.onNodeWithTag("groups_sort_chip_recent_activity").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_row_$betaGroupId").assertIsDisplayed()
        composeRule.onNodeWithTag("group_row_$alphaGroupId").assertDoesNotExist()

        // Switch to Friends tab, then back to Nearby: query, filter, and sort order must persist.
        val _ = composeRule.onNodeWithTag("people_hub_tab_friends").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("people_hub_tab_nearby").performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("radar_census_header").assertTextContains("1 of 3", substring = true)
        val _ = composeRule.onNodeWithTag("radar_row_$liamId").assertIsDisplayed()
        composeRule.onNodeWithTag("radar_row_$mayaId").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("radar_filter_friends").assertIsSelected()
        val _ = composeRule.onNodeWithTag("radar_filter_chip_strip")
            .performScrollToNode(hasTestTag("radar_sort_chip"))
        val _ = composeRule.onNodeWithTag("radar_sort_chip").assertTextContains("Name", substring = true)

        // Switch back to Groups: group search and sort mode must persist.
        val _ = composeRule.onNodeWithTag("people_hub_tab_groups").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_row_$betaGroupId").assertIsDisplayed()
        composeRule.onNodeWithTag("group_row_$alphaGroupId").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("groups_sort_chip_recent_activity").assertIsSelected()

        // Explicit avatar -> object -> avatar switch inside RadarScreen still resets search and filters.
        val _ = composeRule.onNodeWithTag("people_hub_tab_nearby").performClick()
        composeRule.waitForIdle()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_RADAR, "object")
        composeRule.waitForIdle()
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_RADAR, "avatar")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("radar_census_header").assertTextContains("3 avatars", substring = true)
    }

    @Test
    @Config(qualifiers = "w411dp-h900dp")
    fun groupsScreenSearchAndSortSurviveConfigurationChange() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val alphaId = UUID.fromString("50000000-0000-0000-0000-000000000001")
        val betaId = UUID.fromString("50000000-0000-0000-0000-000000000002")
        setSessionFlow(
            app.host.session,
            "_groups",
            listOf(
                GroupInfo(alphaId, "Alpha Builders", acceptNotices = true),
                GroupInfo(betaId, "Beta Explorers", acceptNotices = true),
            ),
        )
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "groups")

        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                GroupsScreen(app.host)
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("groups_search_input").performTextInput("beta")
        val _ = composeRule.onNodeWithTag("groups_sort_chip_recent_activity").performClick()
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_row_$betaId").assertIsDisplayed()
        composeRule.onNodeWithTag("group_row_$alphaId").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("groups_sort_chip_recent_activity").assertIsSelected()
    }

    @Test
    @Config(qualifiers = "w360dp-h760dp")
    fun areaSearchPanelExpandsBeyond320dpAndPreservesQueryAndTogglesAcrossConfigChange() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val session = app.host.session
        for (i in 1..20) {
            session.scene.putForTest(
                SimObject(
                    localId = 8000L + i,
                    fullId = UUID(8L, 8000L + i),
                    pcode = PCode.PRIM,
                    position = Vec3(128f + i, 128f, 30f),
                    text = "Region Lamp $i",
                ),
            )
        }
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_OBJECTS, "nearby")

        val restorationTester = StateRestorationTester(composeRule)
        restorationTester.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(360.dp).height(760.dp)) {
                    AreaSearchPanel(host = app.host)
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                val _ = composeRule.onNodeWithTag("area_search_results_list").fetchSemanticsNode()
                true
            }.getOrDefault(false)
        }

        val listBounds = composeRule.onNodeWithTag("area_search_results_list").getUnclippedBoundsInRoot()
        assertTrue(
            "AreaSearchPanel results list must expand beyond 320.dp (was ${listBounds.height})",
            listBounds.height > 320.dp,
        )

        // Mutate search query and all five boolean filter toggles, then simulate configuration change.
        composeRule.onNodeWithTag("area_search_input").performTextInput("Lamp")
        val _ = composeRule.onNodeWithTag("area_filter_objects").performClick()
        val _ = composeRule.onNodeWithTag("area_filter_avatars").performClick()
        val _ = composeRule.onNodeWithTag("area_filter_scripted").performClick()
        val _ = composeRule.onNodeWithTag("area_filter_hover").performClick()
        val _ = composeRule.onNodeWithTag("area_filter_lights").performClick()
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("area_search_input").assertTextContains("Lamp")
        val _ = composeRule.onNodeWithTag("area_filter_objects").assertIsNotSelected()
        val _ = composeRule.onNodeWithTag("area_filter_avatars").assertIsNotSelected()
        val _ = composeRule.onNodeWithTag("area_filter_scripted").assertIsSelected()
        val _ = composeRule.onNodeWithTag("area_filter_hover").assertIsSelected()
        val _ = composeRule.onNodeWithTag("area_filter_lights").assertIsSelected()
    }
}
