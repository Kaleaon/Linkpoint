package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.viewer.TestLinkpointApp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class CoreScreensComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun disconnectedRootRendersLoginScreenWithCredentialInputsAndGridSelector() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        assertEquals(ConnectionState.DISCONNECTED, app.host.session.state.value)

        composeRule.setContent {
            LinkpointApp(app.host)
        }

        val _ = composeRule.onNodeWithTag("login_scroll_container").assertExists()
        val _ = composeRule.onNodeWithTag("login_grid_selector").assertExists()
        val _ = composeRule.onNodeWithTag("login_name_input").assertExists()
        val _ = composeRule.onNodeWithTag("login_password_input").assertExists()
        val _ = composeRule.onNodeWithTag("login_tos_checkbox").assertExists()
    }

    @Test
    fun loginScreenAcceptsResidentNameAndUpdatesTextState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        composeRule.setContent {
            LinkpointApp(app.host)
        }

        val nameField = composeRule.onNodeWithTag("login_name_input")
        val _ = nameField.performScrollTo()
        nameField.performTextInput("Test Resident")
        val _ = nameField.assertTextContains("Test Resident")
    }

    @Test
    fun loginScreenPasswordVisibilityToggleRespondsToClick() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        composeRule.setContent {
            LinkpointApp(app.host)
        }

        val toggleButton = composeRule.onNodeWithTag("login_password_visibility_button")
        val _ = toggleButton.performScrollTo()
        val _ = toggleButton.assertIsDisplayed()
        val _ = toggleButton.performClick()
        composeRule.waitForIdle()
        val _ = toggleButton.assertIsDisplayed()
    }

    @Test
    fun layoutPackSwitchUpdatesLoginHeaderChromeInRealTime() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        app.host.setLayout("pipboy")

        composeRule.setContent {
            LinkpointApp(app.host)
        }

        val _ = composeRule.onNodeWithTag("login_header_pipboy").assertExists()

        composeRule.runOnUiThread {
            app.host.setLayout("swiss")
        }
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("login_header_swiss").assertExists()
    }

    @Test
    fun loginGridSelectorExposesLocalGridPresetTagAndClearsTosBlocker() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        composeRule.setContent {
            LinkpointApp(app.host)
        }

        val _ = composeRule.onNodeWithTag("login_grid_selector").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("login_preset_grid_local").assertExists().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("login_grid_selector").assertTextContains("On-device Local Region")
        composeRule.onNodeWithTag("login_tos_checkbox").assertDoesNotExist()
    }
}
