package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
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
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class WorldMapLegendSheetComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun legendSheetDisplaysSixLayersWith48DpTargetsPersistsTogglesAndResets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val prefs = app.host.prefs
        WorldMapOverlayLayers.saveToPrefs(prefs, WorldMapOverlayLayers.DEFAULT)

        var layers by mutableStateOf(WorldMapOverlayLayers.fromPrefs(prefs))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldMapLegendSheet(
                    layers = layers,
                    onUpdateLayers = { transform ->
                        val next = transform(layers)
                        layers = next
                        WorldMapOverlayLayers.saveToPrefs(prefs, next)
                    },
                    onReset = {
                        layers = WorldMapOverlayLayers.DEFAULT
                        WorldMapOverlayLayers.saveToPrefs(prefs, WorldMapOverlayLayers.DEFAULT)
                    },
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("world_map_legend_sheet").assertIsDisplayed()

        val allTags = listOf(
            "world_map_legend_toggle_people",
            "world_map_legend_toggle_infohubs",
            "world_map_legend_toggle_land_for_sale",
            "world_map_legend_toggle_general_events",
            "world_map_legend_toggle_moderate_events",
            "world_map_legend_toggle_adult_events",
            "world_map_legend_toggle_photo_memories",
        )
        for (tag in allTags) {
            val _ = composeRule.onNodeWithTag(tag).assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        }
        val _ = composeRule.onNodeWithTag("world_map_legend_reset")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)

        // Default states: People, Land, Photo Memories enabled; Adult Events disabled
        val _ = composeRule.onNodeWithTag("world_map_legend_toggle_people").assertIsOn()
        val _ = composeRule.onNodeWithTag("world_map_legend_toggle_land_for_sale").assertIsOn()
        val _ = composeRule.onNodeWithTag("world_map_legend_toggle_adult_events").assertIsOff()
        val _ = composeRule.onNodeWithTag("world_map_legend_toggle_photo_memories").assertIsOn()

        // Toggle People off, Photo Memories off, and Adult Events on -> persists to Prefs
        val _ = composeRule.onNodeWithTag("world_map_legend_toggle_people")
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("world_map_legend_toggle_photo_memories")
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("world_map_legend_toggle_adult_events")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertFalse(prefs.worldMapShowPeople)
        assertFalse(prefs.worldMapShowPhotoMemories)
        assertTrue(prefs.worldMapShowAdultEvents)
        val _ = composeRule.onNodeWithTag("world_map_legend_toggle_people").assertIsOff()
        val _ = composeRule.onNodeWithTag("world_map_legend_toggle_photo_memories").assertIsOff()
        val _ = composeRule.onNodeWithTag("world_map_legend_toggle_adult_events").assertIsOn()

        // Reloading from Prefs reproduces persisted selections
        val reloaded = WorldMapOverlayLayers.fromPrefs(prefs)
        assertFalse(reloaded.showPeople)
        assertFalse(reloaded.showPhotoMemories)
        assertTrue(reloaded.showAdultEvents)

        // Reset restores defaults and persists them
        val _ = composeRule.onNodeWithTag("world_map_legend_reset")
            .performSemanticsAction(SemanticsActions.OnClick)
        composeRule.waitForIdle()

        assertEquals(WorldMapOverlayLayers.DEFAULT, WorldMapOverlayLayers.fromPrefs(prefs))
        val _ = composeRule.onNodeWithTag("world_map_legend_toggle_people").assertIsOn()
        val _ = composeRule.onNodeWithTag("world_map_legend_toggle_photo_memories").assertIsOn()
        val _ = composeRule.onNodeWithTag("world_map_legend_toggle_adult_events").assertIsOff()
    }
}
