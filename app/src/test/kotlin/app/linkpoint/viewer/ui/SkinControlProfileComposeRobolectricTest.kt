package app.linkpoint.viewer.ui

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.SliderTrackStyle
import app.linkpoint.viewer.theme.SwitchControlStyle
import app.linkpoint.viewer.ui.components.SkinCheckboxIndicator
import app.linkpoint.viewer.ui.components.SkinRadioIndicator
import app.linkpoint.viewer.ui.components.SkinSlider
import app.linkpoint.viewer.ui.components.SkinSwitchIndicator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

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

    @Test
    fun textBearingSwitchStylesRenderLocalizedLabelsAcrossLocalesAndFontScales() {
        val textBearingStyles = listOf(
            Triple(SwitchControlStyle.TERMINAL_BRACKET, "skin_switch_terminal", R.string.shell_skin_switch_terminal_on to R.string.shell_skin_switch_terminal_off),
            Triple(SwitchControlStyle.METRO_BLOCK, "skin_switch_metro", R.string.shell_skin_switch_metro_on to R.string.shell_skin_switch_metro_off),
            Triple(SwitchControlStyle.LCARS_PILL, "skin_switch_lcars", R.string.shell_skin_switch_on to R.string.shell_skin_switch_off),
            Triple(SwitchControlStyle.WINAMP_LED, "skin_switch_winamp", R.string.shell_skin_switch_on to R.string.shell_skin_switch_off),
            Triple(SwitchControlStyle.WIN95_BEVEL, "skin_switch_win95", R.string.shell_skin_switch_on to R.string.shell_skin_switch_off),
        )
        val styleToPack = textBearingStyles.associate { (style, _, _) ->
            style to LayoutPacks.ALL.first { LookResolver.controlProfileFor(it).switchStyle == style }
        }
        assertEquals(5, styleToPack.size)

        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val palette = Palettes.ALL.first()
        var currentChecked by mutableStateOf(true)
        var currentFontScale by mutableFloatStateOf(1.0f)
        var currentLocaleTag by mutableStateOf("de")

        fun localizedContextFor(tag: String) = app.createConfigurationContext(
            Configuration(app.resources.configuration).apply {
                setLocale(Locale.forLanguageTag(tag))
            },
        )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            val localizedContext = localizedContextFor(currentLocaleTag)
            CompositionLocalProvider(
                LocalContext provides localizedContext,
                LocalConfiguration provides localizedContext.resources.configuration,
                LocalDensity provides Density(baseDensity.density, fontScale = currentFontScale),
            ) {
                Column {
                    for ((style, _, _) in textBearingStyles) {
                        val pack = styleToPack.getValue(style)
                        LinkpointTheme(palette = palette, layout = pack) {
                            SkinSwitchIndicator(checked = currentChecked, enabled = true)
                        }
                    }
                }
            }
        }

        val locales = listOf("de", "fr", "ja", "ru", "ar")
        for (localeTag in locales) {
            val expectedCtx = localizedContextFor(localeTag)
            for (scale in listOf(1.0f, 2.0f)) {
                for (checked in listOf(true, false)) {
                    composeRule.runOnUiThread {
                        currentLocaleTag = localeTag
                        currentFontScale = scale
                        currentChecked = checked
                    }
                    composeRule.waitForIdle()
                    for ((_, tag, resPair) in textBearingStyles) {
                        val expectedText = expectedCtx.getString(if (checked) resPair.first else resPair.second)
                        val node = composeRule.onNodeWithTag(tag, useUnmergedTree = true)
                        val _ = node.assertExists()
                        val _ = node.assert(
                            hasText(expectedText, substring = true) or
                                hasAnyDescendant(hasText(expectedText, substring = true)),
                        )
                        val bounds = node.getBoundsInRoot()
                        assertTrue(
                            "Expected non-zero width for $tag in $localeTag at ${scale}x (got ${bounds.right - bounds.left})",
                            (bounds.right - bounds.left) > 0.dp,
                        )
                        assertTrue(
                            "Expected non-zero height for $tag in $localeTag at ${scale}x (got ${bounds.bottom - bounds.top})",
                            (bounds.bottom - bounds.top) > 0.dp,
                        )
                    }
                }
            }
        }
    }

    @Test
    fun chamferedSliderRendersWithoutCrashingOnNarrowWidths() {
        val palette = Palettes.ALL.first()
        val chamferPacks = listOf(LayoutPacks.CYBERPUNK, LayoutPacks.STARGATE)
        val widths = listOf(12.dp, 24.dp, 48.dp, 120.dp)

        for (pack in chamferPacks) {
            assertEquals(SliderTrackStyle.CHAMFERED, LookResolver.controlProfileFor(pack).sliderTrackStyle)
        }

        composeRule.setContent {
            Column {
                for (pack in chamferPacks) {
                    LinkpointTheme(palette = palette, layout = pack) {
                        for (width in widths) {
                            Box(modifier = Modifier.width(width)) {
                                SkinSlider(
                                    value = 0.5f,
                                    onValueChange = {},
                                    modifier = Modifier.testTag("chamfer_slider_${pack.key}_${width.value.toInt()}"),
                                )
                            }
                        }
                    }
                }
            }
        }

        composeRule.waitForIdle()
        for (pack in chamferPacks) {
            for (width in widths) {
                val _ = composeRule
                    .onNodeWithTag("chamfer_slider_${pack.key}_${width.value.toInt()}")
                    .assertExists()
            }
        }
    }
}
