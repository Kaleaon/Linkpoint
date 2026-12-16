package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class PrivacyShieldComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun quickPrefsDrawerTogglesPrivacyShieldWithoutMutatingSavedLabelPreferences() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.setShowHoverText(true)
        host.setShowAvatarNameplates(true)
        host.setPrivacyShieldManualEnabled(false)
        host.onScreenRecordingStateChanged(false)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                QuickPrefsDrawer(
                    host = host,
                    onClose = {},
                )
            }
        }

        val shieldSwitch = composeRule.onNodeWithTag("quick_prefs_privacy_shield")
        val _ = shieldSwitch.performScrollTo()
        val _ = shieldSwitch.assertIsOff()
        val _ = shieldSwitch.performClick()
        composeRule.waitForIdle()

        val _ = shieldSwitch.assertIsOn()
        assertTrue(host.privacyShieldState.value.isActive)
        assertTrue(host.showHoverText.value)
        assertTrue(host.showAvatarNameplates.value)

        val _ = shieldSwitch.performClick()
        composeRule.waitForIdle()
        val _ = shieldSwitch.assertIsOff()
        assertFalse(host.privacyShieldState.value.isActive)
        assertTrue(host.showHoverText.value)
        assertTrue(host.showAvatarNameplates.value)

        // Built-in Privacy Shield routine card is surfaced in QuickRoutinesSection.
        val routineCard = composeRule.onNodeWithTag("quick_routine_card_privacy_shield")
        val _ = routineCard.assertExists()
    }

    @Test
    fun screenshotBannerEnablesPrivacyShieldAndDismissesCleanly() {
        var enabledClicked = false
        var dismissedClicked = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                PrivacyShieldScreenshotBanner(
                    onEnablePrivacyShield = { enabledClicked = true },
                    onDismiss = { dismissedClicked = true },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("privacy_shield_screenshot_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("privacy_shield_screenshot_banner_enable").performClick()
        val _ = composeRule.onNodeWithTag("privacy_shield_screenshot_banner_dismiss").performClick()
        composeRule.waitForIdle()

        assertTrue(enabledClicked)
        assertTrue(dismissedClicked)
    }
}
