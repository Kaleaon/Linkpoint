package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.tools.AoRuntimeState
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Behavioral Robolectric Compose tests for [WorldAoDrawer], verifying the `Yield to Worn HUD AO`
 * switch renders with an accessible touch target, toggles and persists `yieldToHudAo` via
 * `ViewerHost.updateAoSetOptions`, and reflects the yielded HUD state in the drawer subtitle.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class WorldAoDrawerRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun yieldToHudAoSwitchTogglesPersistsAndDrawerDisplaysYieldedSubtitle() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val activeSetId = host.aoProfile.value.activeSet().id
        host.updateAoSetOptions(activeSetId, yieldToHudAo = false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                WorldAoDrawer(
                    host = host,
                    onClose = {},
                )
            }
        }

        val yieldSwitch = composeRule.onNodeWithTag("ao_yield_hud_switch")
        val _ = yieldSwitch
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertIsOff()

        val _ = yieldSwitch.performClick()
        composeRule.waitForIdle()

        assertTrue(host.aoProfile.value.activeSet().yieldToHudAo)
        val _ = yieldSwitch.assertIsOn()

        // Verify persistence through Prefs / AoCodec storage.
        val reloaded = host.prefs.loadAoProfile(host.activeAccountKey(), host.legacyActiveAccountKey())
        assertTrue(reloaded.activeSet().yieldToHudAo)

        // Verify yielded runtime subtitle renders when a HUD AO conflict is active.
        host.aoRuntime.value = AoRuntimeState(
            enabled = true,
            activeSetId = activeSetId,
            activeSetName = host.aoProfile.value.activeSet().name,
            hudAoConflictDetected = true,
            hudAoConflictSourceName = "Firestorm HUD AO",
            yieldedToHudAo = true,
        )
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Yielded to Firestorm HUD AO").assertIsDisplayed()

        // Toggling back off persists false.
        val _ = yieldSwitch.performClick()
        composeRule.waitForIdle()
        assertFalse(host.aoProfile.value.activeSet().yieldToHudAo)
        val _ = yieldSwitch.assertIsOff()
    }
}
