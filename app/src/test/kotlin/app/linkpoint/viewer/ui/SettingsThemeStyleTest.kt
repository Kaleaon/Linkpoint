package app.linkpoint.viewer.ui

import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.PaletteFamily
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import app.linkpoint.viewer.theme.buildLinkpointExtraColors
import app.linkpoint.viewer.theme.family
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsThemeStyleTest {

    @Test
    fun `every layout pack and palette preset group produces readable section accents and valid formatting`() {
        for (layout in LayoutPacks.ALL) {
            val formatted = SettingsThemeStyle.formatTitle("Graphics & Quality", layout)
            if (layout.uppercaseHeaders) {
                assertEquals("GRAPHICS & QUALITY", formatted)
            } else {
                assertEquals("Graphics & Quality", formatted)
            }
            assertEquals(LookResolver.densityTokensFor(layout).listSpacing, SettingsThemeStyle.listSpacing(layout))
        }

        for (palette in Palettes.ALL) {
            val group = palette.family()
            assertTrue(SettingsThemeStyle.presetGroupTagline(group).isNotBlank())
            for (layout in LayoutPacks.ALL) {
                val cs = buildLinkpointColorScheme(palette, layout)
                val extra = buildLinkpointExtraColors(palette, layout)
                for (role in SettingsSectionRole.entries) {
                    val accent = SettingsThemeStyle.sectionAccent(role, group, cs, extra)
                    val bg = ColorContrast.blend(cs.surfaceContainerHigh, accent, 0.24f)
                    val fg = ColorContrast.ensureMinContrast(accent, bg, ColorContrast.WCAG_AA_TEXT)
                    val ratio = ColorContrast.contrastRatio(fg, bg)
                    assertTrue(
                        "Badge contrast failed for ${palette.key} × ${layout.key} × $role ($ratio)",
                        ratio >= ColorContrast.WCAG_AA_TEXT,
                    )
                }
            }
        }
    }

    @Test
    fun `every non-ALL palette preset group has at least one palette`() {
        for (group in PaletteFamily.entries) {
            if (group == PaletteFamily.ALL) continue
            val matches = Palettes.ALL.filter { it.family() == group }
            assertTrue("Preset group ${group.label} should not be empty", matches.isNotEmpty())
        }
    }

    @Test
    fun `color preset groups default to minimized and labelled with expand controls in settings`() {
        fun read(relPath: String): String = listOf(File(relPath), File("app", relPath)).first { it.exists() }.readText()

        val pickerSrc = read("src/main/kotlin/app/linkpoint/viewer/ui/AppearancePicker.kt")
        val styleSrc = read("src/main/kotlin/app/linkpoint/viewer/ui/SettingsThemeStyle.kt")

        // All groups initialize collapsed (emptyList) rather than expanded.
        assertTrue(
            "All colour preset groups must default to minimized",
            pickerSrc.contains("mutableStateOf(emptyList<String>())"),
        )
        assertTrue(pickerSrc.contains("AnimatedVisibility("))
        assertTrue(pickerSrc.contains("testTag(\"preset_group_toggle_\${group.name.lowercase()}\")"))
        assertTrue(pickerSrc.contains("testTag(\"colour_presets_expand_all_toggle\")"))
        assertTrue(pickerSrc.contains("testTag(\"colour_presets_active_summary\")"))
        assertTrue(styleSrc.contains("Icons.Filled.ExpandLess"))
        assertTrue(styleSrc.contains("Icons.Filled.ExpandMore"))
    }
}
