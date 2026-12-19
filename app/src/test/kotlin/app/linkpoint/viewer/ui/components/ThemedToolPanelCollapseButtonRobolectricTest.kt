package app.linkpoint.viewer.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.BuildStudioSheet
import app.linkpoint.viewer.ui.PhototoolsDrawer
import app.linkpoint.viewer.ui.PoserDrawer
import app.linkpoint.viewer.ui.QuickPrefsDrawer
import app.linkpoint.viewer.ui.WorldAoDrawer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Behavioral Robolectric Compose tests for [ThemedToolPanelCollapseButton] and the world tool
 * panels that delegate to it, verifying preserved test tags, >= 48dp touch targets, localized
 * expand/collapse content descriptions, and toggle callbacks.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ThemedToolPanelCollapseButtonRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun collapseButtonTogglesPanelBodyTouchTargetAndContentDescription() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val collapseLabel = app.getString(R.string.world_tool_dock_collapse)
        val expandLabel = app.getString(R.string.world_tool_dock_expand)
        var collapsed by mutableStateOf(false)
        var toggleCount = 0
        val captured = mutableListOf<UiInteractionSound>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    ThemedToolPanel(
                        title = "Sample Tool",
                        showBody = !collapsed,
                        headerActions = {
                            ThemedToolPanelCollapseButton(
                                collapsed = collapsed,
                                onToggle = {
                                    toggleCount++
                                    collapsed = !collapsed
                                },
                                testTag = "sample_collapse_toggle",
                            )
                        },
                    ) {
                        Text(
                            text = "Tool body",
                            modifier = Modifier.testTag("sample_panel_body"),
                        )
                    }
                }
            }
        }

        val toggleButton = composeRule.onNodeWithTag("sample_collapse_toggle")
        val _ = toggleButton
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals(collapseLabel)
        val _ = composeRule.onNodeWithTag("sample_panel_body").assertIsDisplayed()

        val _ = toggleButton.performClick()
        composeRule.waitForIdle()

        assertEquals(1, toggleCount)
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF), captured)
        val _ = toggleButton.assertContentDescriptionEquals(expandLabel)
        composeRule.onNodeWithTag("sample_panel_body").assertDoesNotExist()

        captured.clear()
        val _ = toggleButton.performClick()
        composeRule.waitForIdle()

        assertEquals(2, toggleCount)
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON), captured)
        val _ = toggleButton.assertContentDescriptionEquals(collapseLabel)
        val _ = composeRule.onNodeWithTag("sample_panel_body").assertIsDisplayed()
    }

    @Test
    fun collapseButtonSuppressesAudioWhenPlayInteractionSoundIsFalse() {
        var collapsed by mutableStateOf(false)
        var toggleCount = 0
        val captured = mutableListOf<UiInteractionSound>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    ThemedToolPanelCollapseButton(
                        collapsed = collapsed,
                        onToggle = {
                            toggleCount++
                            collapsed = !collapsed
                        },
                        testTag = "silent_collapse_toggle",
                        playInteractionSound = false,
                    )
                }
            }
        }

        val _ = composeRule.onNodeWithTag("silent_collapse_toggle").performClick()
        composeRule.waitForIdle()
        assertEquals(1, toggleCount)
        assertEquals(emptyList<UiInteractionSound>(), captured)
    }

    @Test
    fun buildStudioSheetPreservesCollapseButtonTagTouchTargetAndToggle() {
        assertPanelCollapseContract(tag = "build_studio_collapse_toggle") { app, collapsed, onToggle ->
            BuildStudioSheet(
                host = app.host,
                selectedObject = null,
                onClose = {},
                collapsedOverride = collapsed,
                onToggleCollapsedOverride = onToggle,
            )
        }
    }

    @Test
    fun quickPrefsDrawerPreservesCollapseButtonTagTouchTargetAndToggle() {
        assertPanelCollapseContract(tag = "quick_prefs_collapse_toggle") { app, collapsed, onToggle ->
            QuickPrefsDrawer(
                host = app.host,
                onClose = {},
                collapsedOverride = collapsed,
                onToggleCollapsedOverride = onToggle,
            )
        }
    }

    @Test
    fun poserDrawerPreservesCollapseButtonTagTouchTargetAndToggle() {
        assertPanelCollapseContract(tag = "poser_collapse_toggle") { app, collapsed, onToggle ->
            PoserDrawer(
                host = app.host,
                onClose = {},
                collapsedOverride = collapsed,
                onToggleCollapsedOverride = onToggle,
            )
        }
    }

    @Test
    fun phototoolsDrawerPreservesCollapseButtonTagTouchTargetAndToggle() {
        assertPanelCollapseContract(tag = "phototools_collapse_toggle") { app, collapsed, onToggle ->
            PhototoolsDrawer(
                host = app.host,
                cameraRig = null,
                onClose = {},
                collapsedOverride = collapsed,
                onToggleCollapsedOverride = onToggle,
            )
        }
    }

    @Test
    fun worldAoDrawerPreservesCollapseButtonTagTouchTargetAndToggle() {
        assertPanelCollapseContract(tag = "ao_collapse_toggle") { app, collapsed, onToggle ->
            WorldAoDrawer(
                host = app.host,
                onClose = {},
                collapsedOverride = collapsed,
                onToggleCollapsedOverride = onToggle,
            )
        }
    }

    private fun assertPanelCollapseContract(
        tag: String,
        content: @androidx.compose.runtime.Composable (
            app: TestLinkpointApp,
            collapsed: Boolean,
            onToggle: () -> Unit,
        ) -> Unit,
    ) {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val collapseLabel = app.getString(R.string.world_tool_dock_collapse)
        val expandLabel = app.getString(R.string.world_tool_dock_expand)
        var collapsed by mutableStateOf(false)
        var toggleCount = 0
        val captured = mutableListOf<UiInteractionSound>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { captured += it }) {
                    content(app, collapsed) {
                        toggleCount++
                        collapsed = !collapsed
                    }
                }
            }
        }

        val toggleButton = composeRule.onNodeWithTag(tag)
        val _ = toggleButton
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .assertContentDescriptionEquals(collapseLabel)

        captured.clear()
        val _ = toggleButton.performClick()
        composeRule.waitForIdle()

        assertEquals(1, toggleCount)
        assertEquals(listOf(UiInteractionSound.TOGGLE_OFF), captured)
        val _ = toggleButton.assertContentDescriptionEquals(expandLabel)

        captured.clear()
        val _ = toggleButton.performClick()
        composeRule.waitForIdle()

        assertEquals(2, toggleCount)
        assertEquals(listOf(UiInteractionSound.TOGGLE_ON), captured)
        val _ = toggleButton.assertContentDescriptionEquals(collapseLabel)
    }
}
