package app.linkpoint.viewer.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.core.env.AvatarLoadingSilhouetteMode
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class AvatarSilhouetteSettingsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun avatarsTabExposesSilhouetteModeSelectorAndUpdatesHostPreference() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences("avatar_silhouette_settings_test", Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        val host = ViewerHost(app, Prefs(sp, DeviceTierDefaults.forTier(DeviceTier.STANDARD)))

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    GraphicsSettingsPanel(host = host, presetGroup = PaletteFamily.ALL)
                }
            }
        }

        // Switch to the Mesh & Avatars tab.
        val avatarsTab = composeRule.onNodeWithText("Mesh & Avatars")
        val _ = avatarsTab.performScrollTo()
        val _ = avatarsTab.performClick()
        composeRule.waitForIdle()

        // Default is FRESNEL_REVEAL.
        val fresnelNode = composeRule.onNodeWithTag("settings_avatar_silhouette_fresnel_reveal")
        val _ = fresnelNode.performScrollTo()
        val _ = fresnelNode.assertIsSelected()
        assertEquals(AvatarLoadingSilhouetteMode.FRESNEL_REVEAL, host.auroraSettings.value.avatarLoadingSilhouetteMode)

        // Select Simple Silhouette.
        val simpleNode = composeRule.onNodeWithTag("settings_avatar_silhouette_simple_silhouette")
        val _ = simpleNode.performScrollTo()
        val _ = simpleNode.performClick()
        composeRule.waitForIdle()
        val _ = simpleNode.assertIsSelected()
        assertEquals(AvatarLoadingSilhouetteMode.SIMPLE_SILHOUETTE, host.auroraSettings.value.avatarLoadingSilhouetteMode)

        // Select Off.
        val offNode = composeRule.onNodeWithTag("settings_avatar_silhouette_off")
        val _ = offNode.performScrollTo()
        val _ = offNode.performClick()
        composeRule.waitForIdle()
        val _ = offNode.assertIsSelected()
        assertEquals(AvatarLoadingSilhouetteMode.OFF, host.auroraSettings.value.avatarLoadingSilhouetteMode)
    }
}
