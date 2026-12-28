package app.linkpoint.viewer.ui.components

import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertRangeInfoEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Behavioral Robolectric Compose tests for [ThemedLinearTrack] accessibility progress semantics
 * (WCAG 2.2 SC 4.1.2 Name, Role, Value and SC 1.3.1 Info and Relationships).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ThemedLinearTrackRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun exposesDeterminateProgressBarRangeInfoByDefault() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedLinearTrack(
                    progress = 0.65f,
                    modifier = Modifier.testTag("default_track"),
                )
            }
        }

        val node = composeRule.onNodeWithTag("default_track")
        val _ = node.assertRangeInfoEquals(ProgressBarRangeInfo(current = 0.65f, range = 0f..1f))
        val config = node.fetchSemanticsNode().config
        assertNull(config.getOrNull(SemanticsProperties.ContentDescription))
        assertNull(config.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test
    fun clampsOutOfRangeAndNanProgressValuesIntoUnitInterval() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedLinearTrack(
                    progress = -0.35f,
                    modifier = Modifier.testTag("underflow_track"),
                )
                ThemedLinearTrack(
                    progress = 1.75f,
                    modifier = Modifier.testTag("overflow_track"),
                )
                ThemedLinearTrack(
                    progress = Float.NaN,
                    modifier = Modifier.testTag("nan_track"),
                )
            }
        }

        val _ = composeRule.onNodeWithTag("underflow_track")
            .assertRangeInfoEquals(ProgressBarRangeInfo(current = 0f, range = 0f..1f))
        val _ = composeRule.onNodeWithTag("overflow_track")
            .assertRangeInfoEquals(ProgressBarRangeInfo(current = 1f, range = 0f..1f))
        val _ = composeRule.onNodeWithTag("nan_track")
            .assertRangeInfoEquals(ProgressBarRangeInfo(current = 0f, range = 0f..1f))
    }

    @Test
    fun propagatesNonBlankContentAndStateDescriptionsAndIgnoresBlankValues() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedLinearTrack(
                    progress = 0.4f,
                    contentDescription = "Parcel prim usage",
                    stateDescription = "40 percent",
                    modifier = Modifier.testTag("labeled_track"),
                )
                ThemedLinearTrack(
                    progress = 0.5f,
                    contentDescription = "   ",
                    stateDescription = "",
                    modifier = Modifier.testTag("blank_descriptions_track"),
                )
            }
        }

        val labeledNode = composeRule.onNodeWithTag("labeled_track")
        val _ = labeledNode
            .assertRangeInfoEquals(ProgressBarRangeInfo(current = 0.4f, range = 0f..1f))
            .assertContentDescriptionEquals("Parcel prim usage")
        assertEquals(
            "40 percent",
            labeledNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
        )

        val blankConfig = composeRule.onNodeWithTag("blank_descriptions_track").fetchSemanticsNode().config
        assertEquals(
            ProgressBarRangeInfo(current = 0.5f, range = 0f..1f),
            blankConfig.getOrNull(SemanticsProperties.ProgressBarRangeInfo),
        )
        assertNull(blankConfig.getOrNull(SemanticsProperties.ContentDescription))
        assertNull(blankConfig.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test
    fun decorativeSuppressesProgressAndLabelSemanticsWhilePreservingTestTag() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ThemedLinearTrack(
                    progress = 0.8f,
                    contentDescription = "Ignored label",
                    stateDescription = "Ignored state",
                    decorative = true,
                    modifier = Modifier.testTag("decorative_track"),
                )
            }
        }

        val config = composeRule.onNodeWithTag("decorative_track").fetchSemanticsNode().config
        assertNull(config.getOrNull(SemanticsProperties.ProgressBarRangeInfo))
        assertNull(config.getOrNull(SemanticsProperties.ContentDescription))
        assertNull(config.getOrNull(SemanticsProperties.StateDescription))
    }

    @Test
    fun linkpointStateBlockDeterminateProgressExposesRangeInfoAndLocalizedLabel() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val expectedLabel = app.getString(R.string.state_block_loading_progress_cd)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LinkpointStateBlock(
                    kind = StateBlockKind.LOADING,
                    message = "Loading assets...",
                    progress = 0.55f,
                )
            }
        }

        val matchingNodes = composeRule.onAllNodes(
            androidx.compose.ui.test.hasProgressBarRangeInfo(
                ProgressBarRangeInfo(current = 0.55f, range = 0f..1f),
            ),
        ).fetchSemanticsNodes()
        assertEquals(1, matchingNodes.size)
        assertEquals(
            listOf(expectedLabel),
            matchingNodes.single().config.getOrNull(SemanticsProperties.ContentDescription),
        )
    }
}
