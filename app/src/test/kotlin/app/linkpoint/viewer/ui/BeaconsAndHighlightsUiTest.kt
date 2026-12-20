package app.linkpoint.viewer.ui

import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.scene.BeaconCategory
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class BeaconsAndHighlightsUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun quickPrefsDrawerTogglesAllSixCategoriesAndHighlightTransparentIndependentlyOfActiveBeacon() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val pin = WorldBeacon(label = "Area Search Target", position = Vec3(128f, 128f, 25f), localId = 42L)
        host.setActiveBeacon(pin)

        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                QuickPrefsDrawer(host = host, onClose = {})
            }
        }

        val highlightNode = composeRule.onNodeWithTag("quick_prefs_highlight_transparent")
        val _ = highlightNode.performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(host.renderDebugFilter.value.highlightTransparent)

        for (category in BeaconCategory.entries) {
            val tag = "quick_prefs_beacon_${category.name.lowercase()}"
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.performScrollTo().performClick()
            composeRule.waitForIdle()
            assertTrue("Expected $category enabled", host.renderDebugFilter.value.isBeaconCategoryEnabled(category))
        }

        // Clearing diagnostic overlays clears all category beacons & highlight without erasing Area Search activeBeacon.
        val clearNode = composeRule.onNodeWithTag("quick_prefs_clear_overlays")
        val _ = clearNode.performScrollTo().performClick()
        composeRule.waitForIdle()

        assertFalse(host.renderDebugFilter.value.hasActiveDiagnosticOverlays)
        assertNotNull(host.activeBeacon.value)
        assertEquals(pin, host.activeBeacon.value)

        // Clearing activeBeacon independently does not alter category beacon state.
        host.setBeaconCategoryEnabled(BeaconCategory.SOUND, true)
        host.setActiveBeacon(null)
        assertNull(host.activeBeacon.value)
        assertTrue(host.renderDebugFilter.value.showSoundBeacons)
    }

    @Test
    fun developerSettingsScreenExposesBeaconsAndHighlightTransparentControls() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host

        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                DeveloperSettingsScreen(host = host)
            }
        }

        val _ = composeRule.onNodeWithTag("developer_settings_screen").assertExists()
        val _ = composeRule.onNode(hasScrollAction()).performScrollToKey("dev_settings_beacons_panel")
        val _ = composeRule.onNodeWithTag("dev_settings_beacons_panel").assertExists()
        val _ = composeRule.onNodeWithTag("dev_settings_highlight_transparent_toggle").performClick()
        composeRule.waitForIdle()
        assertTrue(host.renderDebugFilter.value.highlightTransparent)

        val _ = composeRule.onNodeWithTag("dev_settings_beacon_sound_toggle").performClick()
        composeRule.waitForIdle()
        assertTrue(host.renderDebugFilter.value.showSoundBeacons)

        val _ = composeRule.onNodeWithTag("dev_settings_clear_overlays_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(host.renderDebugFilter.value.hasActiveDiagnosticOverlays)
    }
}
