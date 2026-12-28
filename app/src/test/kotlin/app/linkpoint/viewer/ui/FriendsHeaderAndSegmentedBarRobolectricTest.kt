package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.SubViewEntry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.SegStyle
import app.linkpoint.viewer.ui.components.SEGMENTED_SUBVIEW_PANEL_SCROLL_THRESHOLD_DP
import app.linkpoint.viewer.ui.components.ThemedSegmentedSubViewBar
import app.linkpoint.viewer.ui.components.shouldScrollSegmentedSubViewBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Behavioral regression tests for GitHub issue #853:
 * - Friends panel stacked header gives the own-name text full panel width on a single line
 *   with CONFERENCE and My Profile actions flowing underneath without overlap.
 * - [ThemedSegmentedSubViewBar] enables horizontal scrolling when the available panel width
 *   is under [SEGMENTED_SUBVIEW_PANEL_SCROLL_THRESHOLD_DP] (360.dp), even on wide windows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class FriendsHeaderAndSegmentedBarRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun shouldScrollSegmentedSubViewBarUsesPanelWidthThresholdIndependentlyOfWindowWidth() {
        assertEquals(360.dp, SEGMENTED_SUBVIEW_PANEL_SCROLL_THRESHOLD_DP)

        // Narrow panel beside a nav rail on a wide window must scroll
        assertTrue(
            shouldScrollSegmentedSubViewBar(
                entryCount = 3,
                explicitScrollable = false,
                segStyle = SegStyle.FILL,
                windowWidthDp = 840.dp,
                panelWidthDp = 300.dp,
                fontScale = 1.0f,
            ),
        )
        assertTrue(
            shouldScrollSegmentedSubViewBar(
                entryCount = 3,
                explicitScrollable = false,
                segStyle = SegStyle.TEXT,
                windowWidthDp = 840.dp,
                panelWidthDp = 359.dp,
                fontScale = 1.0f,
            ),
        )

        // Panel at or above 360.dp keeps equal-weight non-scrolling layout for <= 3 tabs
        assertFalse(
            shouldScrollSegmentedSubViewBar(
                entryCount = 3,
                explicitScrollable = false,
                segStyle = SegStyle.FILL,
                windowWidthDp = 840.dp,
                panelWidthDp = 360.dp,
                fontScale = 1.0f,
            ),
        )
        assertFalse(
            shouldScrollSegmentedSubViewBar(
                entryCount = 3,
                explicitScrollable = false,
                segStyle = SegStyle.TEXT,
                windowWidthDp = 840.dp,
                panelWidthDp = 420.dp,
                fontScale = 1.0f,
            ),
        )
    }

    @Test
    fun friendsHeaderStacksFullWidthSingleLineNameAboveFlowedActionsOnNarrowPanel() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val panelWidth = 280.dp

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(panelWidth).height(640.dp)) {
                    FriendsScreen(app.host)
                }
            }
        }

        val nameNode = composeRule.onNodeWithTag("friends_self_name_header")
        val conferenceNode = composeRule.onNodeWithTag("friends_conference_select_toggle")
        val profileNode = composeRule.onNodeWithTag("people_my_profile_button")

        val _ = nameNode.assertIsDisplayed()
        val _ = conferenceNode.assertIsDisplayed()
        val _ = profileNode.assertIsDisplayed()

        val nameBounds = nameNode.getUnclippedBoundsInRoot()
        val conferenceBounds = conferenceNode.getUnclippedBoundsInRoot()
        val profileBounds = profileNode.getUnclippedBoundsInRoot()

        // Name header spans the full panel width minus horizontal padding (24.dp), not ~1 char.
        assertTrue(
            "Expected own-name header to span panel width, was ${nameBounds.width}",
            nameBounds.width >= 240.dp,
        )
        // Name stays on a single line instead of wrapping one character per line.
        assertTrue(
            "Expected single-line own-name header height < 40.dp, was ${nameBounds.height}",
            nameBounds.height < 40.dp,
        )
        // Actions sit strictly below the name header without overlapping it.
        assertTrue(
            "Expected CONFERENCE chip below name header (chip top=${conferenceBounds.top}, name bottom=${nameBounds.bottom})",
            conferenceBounds.top >= nameBounds.bottom,
        )
        assertTrue(
            "Expected My Profile button below name header (button top=${profileBounds.top}, name bottom=${nameBounds.bottom})",
            profileBounds.top >= nameBounds.bottom,
        )
    }

    @Test
    @Config(qualifiers = "w840dp-h800dp")
    fun segmentedSubViewBarScrollsOnNarrowPanelAndFitsWithoutScrollOnWidePanel() {
        val entries = listOf(
            SubViewEntry(id = "all", label = "All Friends", shortLabel = "ALL"),
            SubViewEntry(id = "online", label = "Online", shortLabel = "ON"),
            SubViewEntry(id = "offline", label = "Offline", shortLabel = "OFF"),
        )
        var selected by mutableStateOf("all")
        var containerWidth by mutableStateOf(300.dp)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first(), layout = LayoutPacks.DEFAULT) {
                Box(Modifier.width(containerWidth)) {
                    ThemedSegmentedSubViewBar(
                        entries = entries,
                        selectedId = selected,
                        onSelect = { selected = it },
                        scrollable = false,
                    )
                }
            }
        }

        val horizontalScrollMatcher = SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange)

        // Under 360.dp panel width (even on an 840.dp window): bar enables horizontal scrolling.
        val _ = composeRule.onAllNodes(horizontalScrollMatcher).assertCountEquals(1)

        // Tab selection works while scrolling.
        val _ = composeRule.onNodeWithTag("subview_tab_online").performClick()
        composeRule.waitForIdle()
        assertEquals("online", selected)

        // At 480.dp panel width (>= 360.dp): equal-weight non-scrolling bar.
        containerWidth = 480.dp
        composeRule.waitForIdle()
        val _ = composeRule.onAllNodes(horizontalScrollMatcher).assertCountEquals(0)

        val _ = composeRule.onNodeWithTag("subview_tab_offline").performClick()
        composeRule.waitForIdle()
        assertEquals("offline", selected)
    }
}
