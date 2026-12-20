package app.linkpoint.viewer.handoff

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.login.Grid
import app.linkpoint.viewer.LoginUi
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.ConnectionSettingsPanel
import app.linkpoint.viewer.ui.LinkpointApp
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
class AndroidHandoffSettingsAndIntentTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `handoff settings default to handoff on and local release off, and toggle independently`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host

        assertTrue("Android 17 Handoff should default to enabled", host.androidHandoffEnabled.value)
        assertFalse("Local-network session release must default to off until opted in", host.localHandoffReleaseEnabled.value)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ConnectionSettingsPanel(
                        host = host,
                        presetGroup = PaletteFamily.entries.first(),
                    )
                }
            }
        }

        val handoffToggle = composeRule.onNodeWithTag("settings_android_handoff_toggle")
        val localReleaseToggle = composeRule.onNodeWithTag("settings_local_handoff_release_toggle")
        val _ = handoffToggle.performScrollTo().assertExists()
        val _ = localReleaseToggle.performScrollTo().assertExists()

        // Opt in to local-network session release
        val _ = localReleaseToggle.performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(host.localHandoffReleaseEnabled.value)
        assertTrue(host.prefs.localHandoffReleaseEnabled)

        // Toggle Android 17 Handoff off independently
        val _ = handoffToggle.performScrollTo().performClick()
        composeRule.waitForIdle()
        assertFalse(host.androidHandoffEnabled.value)
        assertFalse(host.prefs.androidHandoffEnabled)
        assertNull(host.buildHandoffPayload(includeLocalRelease = true))
    }

    @Test
    fun `intent round-trip restores ViewerHost navigation, login destination, and handoff banner`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host

        val payload = HandoffPayload(
            tab = "MAP",
            moreScreen = null,
            gridKey = "agni",
            regionName = "Ahern",
            x = 128,
            y = 135,
            z = 26,
            localServiceId = "lp-ho-a1b2c3d4",
            localNonce = "opaque-one-time-token",
        )
        val bundle = HandoffPayloadCodec.toPersistableBundle(payload)
        val intent = Intent(Intent.ACTION_MAIN).apply {
            for (key in bundle.keySet()) {
                putExtra(key, bundle.getString(key))
            }
        }

        val parsed = HandoffPayloadCodec.parseFromIntent(intent)
        assertNotNull(parsed)
        assertEquals("MAP", parsed!!.tab)
        assertEquals("Ahern", parsed.regionName)
        assertEquals("lp-ho-a1b2c3d4", parsed.localServiceId)
        assertEquals("opaque-one-time-token", parsed.localNonce)

        HandoffPayloadCodec.clearFromIntent(intent)
        assertNull(HandoffPayloadCodec.parseFromIntent(intent))

        host.handleIncomingHandoff(parsed)
        assertEquals("MAP", host.activeAppTab.value)
        assertEquals("Ahern", host.pendingLoginDestination.value?.region)
        assertEquals("Ahern", host.pendingHandoffSession.value?.regionName)
        assertEquals("lp-ho-a1b2c3d4", host.pendingHandoffSession.value?.localServiceId)

        // Simulate fallback to already_logged_in and verify guided retry controls render on LoginScreen
        host.loginUi.value = LoginUi.Failed(
            message = "This account is already logged in. Wait a minute and try again, or log out of the other session.",
            code = "already_logged_in",
        )

        composeRule.setContent {
            LinkpointApp(host)
        }

        val banner = composeRule.onNodeWithTag("login_handoff_banner")
        val _ = banner.performScrollTo()
        val _ = banner.assertIsDisplayed()

        val retryButton = composeRule.onNodeWithTag("login_already_logged_in_retry_button")
        val _ = retryButton.performScrollTo()
        val _ = retryButton.assertIsDisplayed()
    }

    @Test
    fun `incoming handoff received while LoginScreen is already mounted switches gridKey`() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.selectActiveGrid("agni")

        composeRule.setContent {
            LinkpointApp(host)
        }
        composeRule.waitForIdle()
        assertEquals("agni", host.prefs.gridKey)
        val _ = composeRule.onNodeWithTag("login_grid_selector").assertTextContains(Grid.AGNI.label, substring = true)

        // Dispatch an incoming handoff targeting Aditi while LoginScreen is already mounted.
        composeRule.runOnIdle {
            host.handleIncomingHandoff(
                HandoffPayload(
                    tab = "CHAT",
                    moreScreen = null,
                    gridKey = "aditi",
                    regionName = "Morris",
                    x = 128,
                    y = 128,
                    z = 25,
                ),
            )
        }
        composeRule.waitForIdle()

        assertEquals("aditi", host.prefs.gridKey)
        assertEquals("aditi", host.pendingHandoffSession.value?.gridKey)
        assertEquals("Morris", host.pendingHandoffSession.value?.regionName)
        val _ = composeRule.onNodeWithTag("login_grid_selector").assertTextContains(Grid.ADITI.label, substring = true)
    }
}
