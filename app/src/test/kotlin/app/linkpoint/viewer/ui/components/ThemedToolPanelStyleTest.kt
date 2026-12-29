package app.linkpoint.viewer.ui.components

import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.ShadowPolicy
import app.linkpoint.viewer.theme.SurfaceTreatment
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import app.linkpoint.viewer.theme.buildLinkpointExtraColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
                    NavChrome.WIN95_CLASSIC,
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

    @Test
    fun panelChromeStyleAndShaderBackdropPolicyCoverFrostedGlossAndOverrides() {
        val palette = Palettes.ALL.first()
        val typo = Typography()
        val overrideColor = Color(0xFF335577)

        for (pack in LayoutPacks.ALL) {
            val cs = buildLinkpointColorScheme(palette, pack)
            val extra = buildLinkpointExtraColors(palette, pack)
            val resolved = LookResolver.resolve(pack, cs, extra)
            val style = panelChromeStyle(
                pack = pack,
                accentColor = cs.primary,
                colorScheme = cs,
                typography = typo,
                extra = extra,
                resolvedLook = resolved,
            )
            val treatment = LookResolver.surfaceTreatmentFor(pack)

            when (treatment) {
                SurfaceTreatment.FROSTED -> {
                    assertTrue("${pack.key} must use shader backdrop without override", chromeSurfaceUsesShaderBackdrop(pack))
                    assertEquals("${pack.key} panel containerColor must be Color.Transparent", Color.Transparent, style.containerColor)
                    assertFalse(
                        "${pack.key} FROSTED must disable shader backdrop when containerColorOverride is set",
                        chromeSurfaceUsesShaderBackdrop(pack, hasContainerColorOverride = true),
                    )
                    assertEquals(
                        "${pack.key} FROSTED with override must keep opaque override color",
                        overrideColor,
                        resolveChromeSurfaceContainerColor(pack, overrideColor, hasContainerColorOverride = true),
                    )
                }

                SurfaceTreatment.GLOSS -> {
                    assertTrue("${pack.key} must use shader backdrop", chromeSurfaceUsesShaderBackdrop(pack))
                    assertEquals("${pack.key} panel containerColor must be Color.Transparent", Color.Transparent, style.containerColor)
                    assertEquals(
                        "${pack.key} GLOSS with override stays transparent so frutigerAeroGloss paints tint",
                        Color.Transparent,
                        resolveChromeSurfaceContainerColor(pack, overrideColor, hasContainerColorOverride = true),
                    )
                }

                SurfaceTreatment.BEVEL, SurfaceTreatment.STANDARD -> {
                    assertFalse("${pack.key} must not use shader backdrop", chromeSurfaceUsesShaderBackdrop(pack))
                    assertEquals("${pack.key} must keep resolved.panelSurface", resolved.panelSurface, style.containerColor)
                    assertEquals(
                        "${pack.key} with override must keep override color",
                        overrideColor,
                        resolveChromeSurfaceContainerColor(pack, overrideColor, hasContainerColorOverride = true),
                    )
                }
            }
        }

        // Transparent shader-backed panels zero shadowElevation
        assertEquals(
            0.dp,
            chromeElevationFor(ShadowPolicy.ELEVATED, elevatedShadow = 8.dp, bevelShadow = 2.dp, isTransparentSurface = true).shadow,
        )
        assertEquals(
            0.dp,
            chromeElevationFor(ShadowPolicy.BEVEL, elevatedShadow = 8.dp, bevelShadow = 2.dp, isTransparentSurface = true).shadow,
        )
    }

    @Test
    fun themedHudChipSkipsOpaqueBackgroundForFrutigerAeroGlossAndPreservesDisabledDimming() {
        val palette = Palettes.ALL.first()
        val aeroPack = LayoutPacks.FRUTIGER_AERO
        val aeroCs = buildLinkpointColorScheme(palette, aeroPack)
        val aeroExtra = buildLinkpointExtraColors(palette, aeroPack)
        val aeroLook = LookResolver.resolve(aeroPack, aeroCs, aeroExtra)

        // Inactive FRUTIGER_AERO chip delegates fill to frutigerAeroGloss (no opaque Modifier.background)
        assertTrue(hudChipUsesShaderBackdrop(NavChrome.FRUTIGER_AERO, isActive = false))
        assertEquals(
            Color.Transparent,
            hudChipBackgroundColor(
                navChrome = NavChrome.FRUTIGER_AERO,
                isActive = false,
                enabled = true,
                activeBaseBg = aeroCs.primary,
                resolvedLook = aeroLook,
                colorScheme = aeroCs,
            ),
        )
        assertEquals(
            Color.Transparent,
            hudChipBackgroundColor(
                navChrome = NavChrome.FRUTIGER_AERO,
                isActive = false,
                enabled = false,
                activeBaseBg = aeroCs.primary,
                resolvedLook = aeroLook,
                colorScheme = aeroCs,
            ),
        )

        // Active FRUTIGER_AERO chip still paints active background and dims when disabled
        assertFalse(hudChipUsesShaderBackdrop(NavChrome.FRUTIGER_AERO, isActive = true))
        val activeEnabledBg = hudChipBackgroundColor(
            navChrome = NavChrome.FRUTIGER_AERO,
            isActive = true,
            enabled = true,
            activeBaseBg = aeroCs.primary,
            resolvedLook = aeroLook,
            colorScheme = aeroCs,
        )
        val activeDisabledBg = hudChipBackgroundColor(
            navChrome = NavChrome.FRUTIGER_AERO,
            isActive = true,
            enabled = false,
            activeBaseBg = aeroCs.primary,
            resolvedLook = aeroLook,
            colorScheme = aeroCs,
        )
        assertEquals(aeroCs.primary, activeEnabledBg)
        assertEquals(aeroCs.primary.alpha * 0.38f, activeDisabledBg.alpha, 0.001f)

        // LIQUID_GLASS inactive and MAC_AQUA active also delegate to shaders
        assertTrue(hudChipUsesShaderBackdrop(NavChrome.LIQUID_GLASS, isActive = false))
        assertTrue(hudChipUsesShaderBackdrop(NavChrome.MAC_AQUA, isActive = true))
        assertFalse(hudChipUsesShaderBackdrop(NavChrome.MAC_AQUA, isActive = false))

        // Non-shader pack preserves opaque inactive fill and disabled dimming
        val standardPack = LayoutPacks.POLISHED
        val standardCs = buildLinkpointColorScheme(palette, standardPack)
        val standardExtra = buildLinkpointExtraColors(palette, standardPack)
        val standardLook = LookResolver.resolve(standardPack, standardCs, standardExtra)
        val inactiveEnabled = hudChipBackgroundColor(
            navChrome = standardPack.navChrome,
            isActive = false,
            enabled = true,
            activeBaseBg = standardCs.primary,
            resolvedLook = standardLook,
            colorScheme = standardCs,
        )
        val inactiveDisabled = hudChipBackgroundColor(
            navChrome = standardPack.navChrome,
            isActive = false,
            enabled = false,
            activeBaseBg = standardCs.primary,
            resolvedLook = standardLook,
            colorScheme = standardCs,
        )
        assertNotEquals(Color.Transparent, inactiveEnabled)
        assertEquals(inactiveEnabled.alpha * 0.38f, inactiveDisabled.alpha, 0.001f)
    }

    @Test
    fun hudSurfaceColorsMaintainWcagContrastAcrossAll64PalettesBy21LayoutPacks() {
        val typo = Typography()
        for (palette in Palettes.ALL) {
            for (pack in LayoutPacks.ALL) {
                val cs = buildLinkpointColorScheme(palette, pack)
                val extra = buildLinkpointExtraColors(palette, pack)
                val (fg, refBg) = hudSurfaceColors(
                    pack = pack,
                    accentColor = cs.primary,
                    colorScheme = cs,
                    typography = typo,
                    extra = extra,
                )
                assertEquals("${palette.key}×${pack.key} refBg must be opaque", 1f, refBg.alpha, 0.001f)
                val ratio = ColorContrast.contrastRatio(fg, refBg)
                assertTrue(
                    "${palette.key}×${pack.key} hudSurfaceColors contrast ${"%.2f".format(ratio)}:1 < 4.5:1",
                    ratio >= ColorContrast.WCAG_AA_TEXT - 0.01,
                )
            }
        }
    }
}
