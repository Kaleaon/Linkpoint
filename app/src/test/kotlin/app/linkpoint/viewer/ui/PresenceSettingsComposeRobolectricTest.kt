package app.linkpoint.viewer.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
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
@Config(sdk = [35], application = TestLinkpointApp::class)
class PresenceSettingsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun presenceSettingsDialogSavesAutoAwayAndGranularAutoResponseSettings() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        var dismissed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                PresenceSettingsDialog(
                    host = app.host,
                    onDismiss = { dismissed = true },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("presence_auto_away_300s").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("presence_auto_away_background_switch").performScrollTo().performClick()

        val _ = composeRule.onNodeWithTag("presence_auto_response_switch").performScrollTo().performClick()
        val standaloneInput = composeRule.onNodeWithTag("presence_auto_response_message_input").performScrollTo()
        standaloneInput.performTextClearance()
        standaloneInput.performTextInput("Online auto-reply text")

        val _ = composeRule.onNodeWithTag("presence_auto_response_non_friends_switch").performScrollTo().performClick()
        val nonFriendsInput = composeRule.onNodeWithTag("presence_auto_response_non_friends_message_input").performScrollTo()
        nonFriendsInput.performTextClearance()
        nonFriendsInput.performTextInput("Friends only text")

        val _ = composeRule.onNodeWithTag("presence_auto_response_muted_switch").performScrollTo().performClick()
        val mutedInput = composeRule.onNodeWithTag("presence_auto_response_muted_message_input").performScrollTo()
        mutedInput.performTextClearance()
        mutedInput.performTextInput("Muted reply text")

        val _ = composeRule.onNodeWithTag("presence_settings_save").performClick()
        composeRule.waitForIdle()

        assertTrue(dismissed)
        val cfg = app.host.session.presenceConfig.value
        assertEquals(300, cfg.autoAwayTimeoutSeconds)
        assertTrue(cfg.autoAwayOnBackground)
        assertTrue(cfg.autoResponseEnabled)
        assertEquals("Online auto-reply text", cfg.autoResponseMessage)
        assertTrue(cfg.autoResponseNonFriendsEnabled)
        assertEquals("Friends only text", cfg.autoResponseNonFriendsMessage)
        assertTrue(cfg.autoResponseMutedEnabled)
        assertEquals("Muted reply text", cfg.autoResponseMutedMessage)
        assertEquals(300, app.host.prefs.autoAwayTimeoutSeconds)
        assertTrue(app.host.prefs.autoAwayOnBackground)
        assertTrue(app.host.prefs.autoResponseEnabled)
    }

    @Test
    fun quickPrefsAutoResponseChipTogglesStandaloneAutoResponse() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setAutoResponseEnabled(false)
        assertFalse(app.host.session.presenceConfig.value.autoResponseEnabled)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                QuickPrefsDrawer(
                    host = app.host,
                    onClose = {},
                )
            }
        }

        val chip = composeRule.onNodeWithTag("quick_prefs_presence_auto_response")
        val _ = chip.performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(app.host.session.presenceConfig.value.autoResponseEnabled)
        assertTrue(app.host.prefs.autoResponseEnabled)

        val _ = chip.performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(app.host.session.presenceConfig.value.autoResponseEnabled)
        assertFalse(app.host.prefs.autoResponseEnabled)
    }
}
