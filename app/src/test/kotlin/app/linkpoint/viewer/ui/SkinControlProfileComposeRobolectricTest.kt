package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.SkinCheckboxIndicator
import app.linkpoint.viewer.ui.components.SkinRadioIndicator
import app.linkpoint.viewer.ui.components.SkinSlider
import app.linkpoint.viewer.ui.components.SkinSwitchIndicator
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class SkinControlProfileComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun all21LayoutPacksRenderExhaustiveSkinNativeControls() {
        val palette = Palettes.ALL.first()
        composeRule.setContent {
            Column {
                for (pack in LayoutPacks.ALL) {
                    LinkpointTheme(palette = palette, layout = pack) {
                        SkinSwitchIndicator(checked = true, enabled = true)
                        SkinCheckboxIndicator(checked = true, enabled = true)
                        SkinRadioIndicator(selected = true, enabled = true)
                        SkinSlider(value = 0.5f, onValueChange = {})
                    }
                }
            }
        }

        val expectedTags = listOf(
            "skin_switch_artdeco",
            "skin_switch_editorial",
            "skin_switch_orbital",
            "skin_switch_compact",
            "skin_switch_m3_expressive",
            "skin_switch_polished",
            "skin_checkbox_editorial",
            "skin_checkbox_orbital",
            "skin_checkbox_compact",
            "skin_checkbox_m3_expressive",
            "skin_checkbox_polished",
            "skin_radio_editorial",
            "skin_radio_orbital",
            "skin_radio_compact",
            "skin_radio_m3_expressive",
            "skin_radio_polished",
        )
        for (tag in expectedTags) {
            val _ = composeRule.onNodeWithTag(tag).assertExists()
        }
    }

    @Test
    fun dockedAndRailLayoutPacksRenderExplicitLoginHeaders() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val packToTag = listOf(
            LayoutPacks.POLISHED.key to "login_header_polished",
            LayoutPacks.COMPACT.key to "login_header_compact",
            LayoutPacks.RULE_RAIL.key to "login_header_artdeco",
            LayoutPacks.METRO.key to "login_header_metro",
        )
        app.host.setLayout(packToTag.first().first)

        composeRule.setContent {
            LinkpointApp(app.host)
        }

        for ((layoutKey, headerTag) in packToTag) {
            composeRule.runOnUiThread {
                app.host.setLayout(layoutKey)
            }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag(headerTag).assertExists()
        }
    }
}
