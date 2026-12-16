package app.linkpoint.viewer.ui.components

import androidx.compose.material3.Typography
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.ShadowPolicy
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import app.linkpoint.viewer.theme.buildLinkpointExtraColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit tests for the refactored single-skeleton [ThemedToolPanel] token table ([panelChromeStyle])
 * and shared shell slot architecture across all 17 [NavChrome] layout packs.
 */
class ThemedToolPanelStyleTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun panelChromeStyleResolvesExactCloseButtonAndIconDimensionsForAll17Packs() {
        val palette = Palettes.ALL.first()
        val typo = Typography()
        val expectedBeveled = setOf(NavChrome.WINAMP_CLASSIC, NavChrome.WIN95_CLASSIC)
        val expected18DpIconPacks = setOf(
            NavChrome.LCARS_SPLIT_FRAME,
            NavChrome.BOTTOM_TERMINAL,
            NavChrome.PIP_BOY,
            NavChrome.LEFT_RAIL,
            NavChrome.COMPACT_DOCK,
            NavChrome.STARGATE_COMMAND,
            NavChrome.MAC_AQUA,
            NavChrome.SWISS_GRID,
            NavChrome.BRUTALIST,
            NavChrome.CYBERPUNK,
        )

        for (layout in LayoutPacks.ALL) {
            val cs = buildLinkpointColorScheme(palette, layout)
            val extra = buildLinkpointExtraColors(palette, layout)
            val style = panelChromeStyle(
                pack = layout,
                accentColor = cs.primary,
                colorScheme = cs,
                typography = typo,
                extra = extra,
            )

            when (layout.navChrome) {
                in expectedBeveled -> {
                    assertEquals(
                        "${layout.key} must use beveled square close button",
                        PanelCloseStyle.BEVELED_SQUARE,
                        style.closeStyle,
                    )
                    assertEquals(
                        "${layout.key} beveled close icon must be 13.dp",
                        13.dp,
                        style.closeIconSize,
                    )
                }

                in expected18DpIconPacks -> {
                    assertEquals(
                        "${layout.key} must use standard IconButton close button",
                        PanelCloseStyle.ICON_BUTTON,
                        style.closeStyle,
                    )
                    assertEquals(
                        "${layout.key} close icon must be 18.dp",
                        18.dp,
                        style.closeIconSize,
                    )
                }

                else -> {
                    assertEquals(
                        "${layout.key} must use standard IconButton close button",
                        PanelCloseStyle.ICON_BUTTON,
                        style.closeStyle,
                    )
                    assertNull(
                        "${layout.key} must preserve Material default (24.dp) close icon size",
                        style.closeIconSize,
                    )
                }
            }
        }
    }

    @Test
    fun panelChromeStylePreservesDistinctPerPackDecorationsAcrossFullMatrix() {
        val typo = Typography()
        for (palette in Palettes.ALL) {
            for (layout in LayoutPacks.ALL) {
                val cs = buildLinkpointColorScheme(palette, layout)
                val extra = buildLinkpointExtraColors(palette, layout)
                val style = panelChromeStyle(
                    pack = layout,
                    accentColor = cs.primary,
                    colorScheme = cs,
                    typography = typo,
                    extra = extra,
                )

                val expectedSpine = when (layout.navChrome) {
                    NavChrome.LCARS_SPLIT_FRAME -> PanelSpineStyle.LCARS_ELBOW
                    NavChrome.LEFT_RAIL -> PanelSpineStyle.ART_DECO_RULE
                    else -> PanelSpineStyle.NONE
                }
                assertEquals("${palette.key}×${layout.key} spine", expectedSpine, style.spine)

                val expectedDivider = when (layout.navChrome) {
                    NavChrome.BOTTOM_EDITORIAL -> PanelDividerStyle.DOUBLE_EDITORIAL

                    NavChrome.LCARS_SPLIT_FRAME,
                    NavChrome.TOP_PIVOT,
                    -> PanelDividerStyle.NONE

                    else -> PanelDividerStyle.SINGLE
                }
                assertEquals("${palette.key}×${layout.key} divider", expectedDivider, style.divider)

                val expectedLeadingBadge = when (layout.navChrome) {
                    NavChrome.ORBITAL_HUD -> PanelLeadingBadge.ORBITAL_DOT
                    NavChrome.STARGATE_COMMAND -> PanelLeadingBadge.STARGATE_CHEVRON
                    NavChrome.WINAMP_CLASSIC -> PanelLeadingBadge.WINAMP_BAR
                    NavChrome.MAC_AQUA -> PanelLeadingBadge.MAC_AQUA_TRAFFIC_LIGHTS
                    NavChrome.M3_EXPRESSIVE -> PanelLeadingBadge.M3_PILL
                    NavChrome.PSP_XMB -> PanelLeadingBadge.PSP_DOT
                    else -> PanelLeadingBadge.NONE
                }
                assertEquals("${palette.key}×${layout.key} leadingBadge", expectedLeadingBadge, style.leadingBadge)

                val expectedTopStrip = when (layout.navChrome) {
                    NavChrome.TOP_PIVOT -> 4.dp
                    NavChrome.PIP_BOY -> 2.dp
                    else -> 0.dp
                }
                assertEquals("${palette.key}×${layout.key} topStripHeight", expectedTopStrip, style.topStripHeight)

                val expectedSubtitlePlacement = when (layout.navChrome) {
                    NavChrome.LCARS_SPLIT_FRAME,
                    NavChrome.BOTTOM_TERMINAL,
                    NavChrome.PIP_BOY,
                    NavChrome.WINAMP_CLASSIC,
                    NavChrome.BRUTALIST,
                    -> PanelSubtitlePlacement.BELOW_HEADER

                    else -> PanelSubtitlePlacement.IN_HEADER
                }
                assertEquals("${palette.key}×${layout.key} subtitlePlacement", expectedSubtitlePlacement, style.subtitlePlacement)
                assertEquals("${palette.key}×${layout.key} shadowPolicy", layout.shadowPolicy, style.shadowPolicy)
                assertEquals(
                    "${palette.key}×${layout.key} elevatedChrome",
                    layout.shadowPolicy == ShadowPolicy.ELEVATED,
                    style.elevatedChrome,
                )
            }
        }
    }

    @Test
    fun panelChromeStyleAndElevationFollowCanonicalShadowPolicyForAll21Packs() {
        val palette = Palettes.ALL.first()
        val typo = Typography()
        val stylesByKey = LayoutPacks.ALL.associate { layout ->
            val cs = buildLinkpointColorScheme(palette, layout)
            val extra = buildLinkpointExtraColors(palette, layout)
            layout.key to panelChromeStyle(
                pack = layout,
                accentColor = cs.primary,
                colorScheme = cs,
                typography = typo,
                extra = extra,
            )
        }

        // PSP XMB must honor its canonical ELEVATED shadowPolicy without a one-off exclusion
        val pspStyle = stylesByKey.getValue(LayoutPacks.PSP_XMB.key)
        assertEquals(ShadowPolicy.ELEVATED, pspStyle.shadowPolicy)
        assertTrue("PSP XMB must have elevatedChrome = true", pspStyle.elevatedChrome)

        // Win95 uses BEVEL shadowPolicy
        val win95Style = stylesByKey.getValue(LayoutPacks.WIN95.key)
        assertEquals(ShadowPolicy.BEVEL, win95Style.shadowPolicy)
        assertFalse("Win95 BEVEL must have elevatedChrome = false", win95Style.elevatedChrome)

        // Brutalist, LCARS, and Metro use NONE shadowPolicy
        for (key in listOf(LayoutPacks.BRUTALIST.key, LayoutPacks.LCARS.key, LayoutPacks.METRO.key)) {
            val style = stylesByKey.getValue(key)
            assertEquals("$key must have ShadowPolicy.NONE", ShadowPolicy.NONE, style.shadowPolicy)
            assertFalse("$key NONE must have elevatedChrome = false", style.elevatedChrome)
        }

        // Verify chromeElevationFor for panel, dialog, and sheet shadows
        assertEquals(ChromeElevation(tonal = 0.dp, shadow = 0.dp), chromeElevationFor(ShadowPolicy.NONE, elevatedShadow = 8.dp, bevelShadow = 2.dp))
        assertEquals(ChromeElevation(tonal = 0.dp, shadow = 2.dp), chromeElevationFor(ShadowPolicy.BEVEL, elevatedShadow = 8.dp, bevelShadow = 2.dp))
        assertEquals(ChromeElevation(tonal = 6.dp, shadow = 8.dp), chromeElevationFor(ShadowPolicy.ELEVATED, elevatedShadow = 8.dp, bevelShadow = 2.dp))
        assertEquals(ChromeElevation(tonal = 0.dp, shadow = 0.dp), chromeElevationFor(ShadowPolicy.NONE, elevatedShadow = 12.dp, bevelShadow = 3.dp))
        assertEquals(ChromeElevation(tonal = 0.dp, shadow = 3.dp), chromeElevationFor(ShadowPolicy.BEVEL, elevatedShadow = 12.dp, bevelShadow = 3.dp))
        assertEquals(ChromeElevation(tonal = 6.dp, shadow = 12.dp), chromeElevationFor(ShadowPolicy.ELEVATED, elevatedShadow = 12.dp, bevelShadow = 3.dp))
    }

    @Test
    fun themedToolPanelUsesSingleSkeletonAndSingleCloseButtonComposable() {
        val src = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/ThemedToolChrome.kt")
        val panelBody = src
            .substringAfter("fun ThemedToolPanel(")
            .substringBefore("private fun PanelSpineDecoration(")

        assertEquals(
            "ThemedToolPanel must render through a single Surface skeleton",
            1,
            Regex("""Surface\s*\(""").findAll(panelBody).count(),
        )
        assertEquals(
            "ThemedToolPanel must delegate close affordance to a single ToolPanelCloseButton call",
            1,
            Regex("""ToolPanelCloseButton\s*\(""").findAll(panelBody).count(),
        )
        assertTrue(
            "ToolPanelCloseButton must preserve tool_panel_close testTag",
            src.contains("testTag(\"tool_panel_close\")"),
        )
    }

    @Test
    fun themedToolPanelAppliesPaneTitleAndOptionalHeaderFocusAcrossAllPacks() {
        assertEquals(21, LayoutPacks.ALL.size)
        val src = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/components/ThemedToolChrome.kt")
        val panelBody = src
            .substringAfter("fun ThemedToolPanel(")
            .substringBefore("private fun PanelSpineDecoration(")

        assertTrue(
            "ThemedToolChrome must expose LocalPanelHeaderFocusRequester",
            src.contains("val LocalPanelHeaderFocusRequester = staticCompositionLocalOf<FocusRequester?>"),
        )
        assertTrue(
            "ThemedToolPanel must accept optional headerFocusRequester defaulting to LocalPanelHeaderFocusRequester",
            panelBody.contains("headerFocusRequester: FocusRequester? = LocalPanelHeaderFocusRequester.current"),
        )
        assertTrue(
            "ThemedToolPanel shared Surface must set paneTitle = title for all 21 NavChrome packs",
            panelBody.contains("semantics { paneTitle = title }"),
        )
        assertTrue(
            "ThemedToolPanel must attach focusable header modifier when headerFocusRequester is provided",
            panelBody.contains(".linkpointFocusableHeader(headerFocusRequester)"),
        )
        assertTrue(
            "ThemedToolPanel must reset LocalPanelHeaderFocusRequester to null for nested content",
            panelBody.contains("LocalPanelHeaderFocusRequester provides null"),
        )
    }
}
