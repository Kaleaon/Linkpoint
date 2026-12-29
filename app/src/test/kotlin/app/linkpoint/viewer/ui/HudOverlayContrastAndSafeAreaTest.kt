package app.linkpoint.viewer.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.MINIMAP_OVERLAY_SCRIM_ALPHA
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import app.linkpoint.viewer.theme.buildLinkpointExtraColors
import app.linkpoint.viewer.theme.mapCartographicPalette
import app.linkpoint.viewer.ui.components.resolveHudFloatingButtonBorderColor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Behavioral contrast and layout unit tests covering HUD scrim contrast, dual-ring halos,
 * avatar nameplate worst-case backdrop contrast, Zen toggle edge separation, dynamic bottom
 * clearance, and safe-area radial menu anchor clamping across all 64 palettes.
 */
class HudOverlayContrastAndSafeAreaTest {

    private fun compositeOver(fg: Color, bg: Color): Color {
        val a = fg.alpha.coerceIn(0f, 1f)
        val inv = 1f - a
        return Color(
            red = fg.red * a + bg.red * inv,
            green = fg.green * a + bg.green * inv,
            blue = fg.blue * a + bg.blue * inv,
            alpha = 1f,
        )
    }

    private fun assertDualLayerSceneContrast(
        label: String,
        fg: Color,
        halo: Color,
        baseFill: Color? = null,
        minRatio: Double = ColorContrast.WCAG_AA_CHROME,
    ) {
        for ((backdropName, backdrop) in listOf("black" to Color.Black, "white" to Color.White)) {
            val underHalo = if (baseFill != null) compositeOver(baseFill, backdrop) else backdrop
            val renderedHalo = compositeOver(halo, underHalo)
            val renderedFg = compositeOver(fg, renderedHalo)
            val fgVsHalo = ColorContrast.contrastRatio(renderedFg, renderedHalo)
            assertTrue(
                "$label over $backdropName: composited fg vs halo contrast $fgVsHalo < $minRatio",
                fgVsHalo >= minRatio,
            )
            val bestOverBackdrop = maxOf(
                ColorContrast.contrastRatio(renderedFg, backdrop),
                ColorContrast.contrastRatio(renderedHalo, backdrop),
            )
            assertTrue(
                "$label over $backdropName: best contrast over $backdropName $bestOverBackdrop < $minRatio",
                bestOverBackdrop >= minRatio,
            )
        }
    }

    @Test
    fun lightThemesUseDarkNeutralOverlayScrimWithAccessibleOnOverlayScrim() {
        for (palette in Palettes.ALL) {
            val extra = buildLinkpointExtraColors(palette)
            val lum = ColorContrast.relativeLuminance(extra.overlayScrim)
            assertTrue(
                "${palette.key}: overlayScrim luminance $lum must be dark (< 0.12) to avoid washing out 3D scenes/map tiles",
                lum < 0.12,
            )
            val textContrast = ColorContrast.contrastRatio(extra.onOverlayScrim, extra.overlayScrim)
            assertTrue(
                "${palette.key}: onOverlayScrim vs overlayScrim contrast $textContrast < 4.5",
                textContrast >= ColorContrast.WCAG_AA_TEXT,
            )
        }
    }

    @Test
    fun sharedMediaVideoOverlayMeetsWcagAaAcrossAll128PaletteModes() {
        assertEquals(64, Palettes.ALL.size)
        val modes = listOf(
            "standard" to LayoutPacks.DEFAULT,
            "void" to LayoutPacks.LCARS,
        )
        val backdrops = listOf(
            "white" to Color.White,
            "black" to Color.Black,
        )
        val failures = mutableListOf<String>()

        for (palette in Palettes.ALL) {
            for ((modeName, layout) in modes) {
                val extra = buildLinkpointExtraColors(palette, layout)
                val tokens = resolveSharedMediaVideoOverlayColors(extra)
                val tag = "${palette.key}+$modeName"

                if (tokens.featherTop.alpha != 0f) {
                    failures += "$tag: featherTop alpha ${tokens.featherTop.alpha} != 0f"
                }
                if (tokens.scrimTop.alpha < 0.80f) {
                    failures += "$tag: scrimTop alpha ${tokens.scrimTop.alpha} < 0.80f"
                }
                if (tokens.scrimBottom.alpha < tokens.scrimTop.alpha) {
                    failures += "$tag: scrimBottom alpha ${tokens.scrimBottom.alpha} < scrimTop alpha ${tokens.scrimTop.alpha}"
                }
                if (tokens.titleColor.alpha < 1f) {
                    failures += "$tag: titleColor must be opaque (alpha=${tokens.titleColor.alpha})"
                }
                if (tokens.timestampColor.alpha < 1f) {
                    failures += "$tag: timestampColor must be opaque (alpha=${tokens.timestampColor.alpha})"
                }

                for ((stopName, scrimStop) in listOf("top" to tokens.scrimTop, "bottom" to tokens.scrimBottom)) {
                    for ((backdropName, backdrop) in backdrops) {
                        val compositedBg = compositeOver(scrimStop, backdrop)
                        val titleRatio = ColorContrast.contrastRatio(tokens.titleColor, compositedBg)
                        if (titleRatio < ColorContrast.WCAG_AA_TEXT) {
                            failures += "$tag ($stopName over $backdropName): title contrast ${"%.2f".format(titleRatio)}:1 < 4.5:1"
                        }
                        val timestampRatio = ColorContrast.contrastRatio(tokens.timestampColor, compositedBg)
                        if (timestampRatio < ColorContrast.WCAG_AA_TEXT) {
                            failures += "$tag ($stopName over $backdropName): timestamp contrast ${"%.2f".format(timestampRatio)}:1 < 4.5:1"
                        }
                    }
                }
            }
        }

        assertTrue(
            "SharedMediaSheet video overlay failed WCAG AA (4.5:1) across 128 palette modes:\n" +
                failures.joinToString("\n"),
            failures.isEmpty(),
        )
    }

    @Test
    fun joystickRingsAndTicksMaintainChromeContrastOverBlackAndWhiteBackdrops() {
        for (palette in Palettes.ALL) {
            val cs = buildLinkpointColorScheme(palette)
            val extra = buildLinkpointExtraColors(palette)
            for ((pressed, runDetent) in listOf(false to false, true to false, true to true)) {
                val style = resolveJoystickContrastColors(cs, extra, isPressed = pressed, isRunDetent = runDetent)
                assertTrue(
                    "${palette.key}: baseFill alpha ${style.baseFill.alpha} should be >= 0.80f",
                    style.baseFill.alpha >= JOYSTICK_BASE_FILL_IDLE_ALPHA - 0.005f,
                )
                assertTrue(
                    "${palette.key}: runGuideRing alpha ${style.runGuideRing.alpha} should be >= 1.0f",
                    style.runGuideRing.alpha >= JOYSTICK_RUN_GUIDE_IDLE_ALPHA - 0.005f,
                )
                assertTrue(
                    "${palette.key}: directionTick alpha ${style.directionTick.alpha} should be >= 1.0f",
                    style.directionTick.alpha >= JOYSTICK_DIRECTION_TICK_ALPHA - 0.005f,
                )
                assertDualLayerSceneContrast(
                    "${palette.key} joystick outer (pressed=$pressed, run=$runDetent)",
                    style.outerBorder,
                    style.outerHalo,
                )
                assertDualLayerSceneContrast(
                    "${palette.key} joystick runGuide (pressed=$pressed, run=$runDetent)",
                    style.runGuideRing,
                    style.guideHalo,
                    baseFill = style.baseFill,
                )
                assertDualLayerSceneContrast(
                    "${palette.key} joystick ticks (pressed=$pressed, run=$runDetent)",
                    style.directionTick,
                    style.tickHalo,
                    baseFill = style.baseFill,
                )
            }
        }
    }

    @Test
    fun stylusReticleHaloMaintainsChromeContrastOverBlackAndWhiteBackdrops() {
        for (palette in Palettes.ALL) {
            val cs = buildLinkpointColorScheme(palette)
            val extra = buildLinkpointExtraColors(palette)
            val worldHalo = resolveStylusReticleHaloColor(cs.primary, extra, cs)
            assertDualLayerSceneContrast("${palette.key} stylus world reticle", cs.primary, worldHalo)

            val hudHalo = resolveStylusReticleHaloColor(cs.tertiary, extra, cs)
            assertDualLayerSceneContrast("${palette.key} stylus HUD reticle", cs.tertiary, hudHalo)
        }
    }

    @Test
    fun minimapRadarLayersMaintainChromeContrastAcrossAll128PaletteModes() {
        assertEquals(64, Palettes.ALL.size)
        val modes = listOf(
            "standard" to LayoutPacks.DEFAULT,
            "void" to LayoutPacks.LCARS,
        )
        for (palette in Palettes.ALL) {
            for ((modeName, layout) in modes) {
                val cs = buildLinkpointColorScheme(palette, layout)
                val extra = buildLinkpointExtraColors(palette, layout)
                val mapPalette = extra.mapCartographicPalette()
                val radar = resolveMinimapRadarContrastColors(cs, extra, mapPalette)
                val washFill = mapPalette.overlayScrim.copy(alpha = MINIMAP_OVERLAY_SCRIM_ALPHA)
                val tag = "${palette.key}+$modeName"

                assertDualLayerSceneContrast(
                    "$tag minimap property line",
                    radar.propertyLineColor,
                    radar.propertyLineHalo,
                    baseFill = washFill,
                )
                assertDualLayerSceneContrast(
                    "$tag minimap object dot",
                    radar.objectDotColor,
                    radar.objectDotHalo,
                    baseFill = washFill,
                )
                assertDualLayerSceneContrast(
                    "$tag minimap shout ring",
                    radar.shoutRingColor,
                    radar.shoutRingHalo,
                    baseFill = washFill,
                )
                assertDualLayerSceneContrast(
                    "$tag minimap chat ring",
                    radar.chatRingColor,
                    radar.chatRingHalo,
                    baseFill = washFill,
                )
                assertDualLayerSceneContrast(
                    "$tag minimap whisper ring",
                    radar.whisperRingColor,
                    radar.whisperRingHalo,
                    baseFill = washFill,
                )
            }
        }
    }

    @Test
    fun avatarNameplateColorsMeetWcagAaAgainstWorstCaseBlackAndWhiteBleedThrough() {
        for (palette in Palettes.ALL) {
            val cs = buildLinkpointColorScheme(palette)
            val pillFill = cs.surfaceContainer.copy(alpha = NAMEPLATE_PILL_ALPHA)
            val bgOverBlack = compositeOver(pillFill, Color.Black)
            val bgOverWhite = compositeOver(pillFill, Color.White)

            val titleColor = resolveNameplateTextColor(cs.onSurface, pillFill)
            val distanceColor = resolveNameplateTextColor(cs.onSurfaceVariant, pillFill)

            assertTrue(
                "${palette.key}: nameplate title over black backdrop < 4.5",
                ColorContrast.contrastRatio(titleColor, bgOverBlack) >= ColorContrast.WCAG_AA_TEXT,
            )
            assertTrue(
                "${palette.key}: nameplate title over white backdrop < 4.5",
                ColorContrast.contrastRatio(titleColor, bgOverWhite) >= ColorContrast.WCAG_AA_TEXT,
            )
            assertTrue(
                "${palette.key}: nameplate distance over black backdrop < 4.5",
                ColorContrast.contrastRatio(distanceColor, bgOverBlack) >= ColorContrast.WCAG_AA_TEXT,
            )
            assertTrue(
                "${palette.key}: nameplate distance over white backdrop < 4.5",
                ColorContrast.contrastRatio(distanceColor, bgOverWhite) >= ColorContrast.WCAG_AA_TEXT,
            )
        }
    }

    @Test
    fun zenToggleButtonMaintainsEdgeSeparationOverBlackAndWhiteBackdrops() {
        for (palette in Palettes.ALL) {
            val cs = buildLinkpointColorScheme(palette)
            val containerOverBlack = compositeOver(cs.surface.copy(alpha = 0.94f), Color.Black)
            val containerOverWhite = compositeOver(cs.surface.copy(alpha = 0.94f), Color.White)
            for (chrome in NavChrome.entries) {
                for (active in listOf(false, true)) {
                    val border = resolveHudFloatingButtonBorderColor(
                        active = active,
                        accent = cs.primary,
                        navChrome = chrome,
                        colorScheme = cs,
                    )
                    val bestOverBlack = maxOf(
                        ColorContrast.contrastRatio(containerOverBlack, Color.Black),
                        ColorContrast.contrastRatio(border, Color.Black),
                    )
                    val bestOverWhite = maxOf(
                        ColorContrast.contrastRatio(containerOverWhite, Color.White),
                        ColorContrast.contrastRatio(border, Color.White),
                    )
                    assertTrue(
                        "${palette.key}/$chrome (active=$active): Zen toggle contrast over black $bestOverBlack < 3.0",
                        bestOverBlack >= ColorContrast.WCAG_AA_CHROME,
                    )
                    assertTrue(
                        "${palette.key}/$chrome (active=$active): Zen toggle contrast over white $bestOverWhite < 3.0",
                        bestOverWhite >= ColorContrast.WCAG_AA_CHROME,
                    )
                }
            }
        }
    }

    @Test
    fun computeHudBottomClearanceRespondsDynamicallyToCaptionsAndFontScale() {
        // Fallback before first onSizeChanged matches legacy 70.dp clearance
        assertEquals(
            70.dp,
            computeHudBottomClearance(measuredBottomHudHeight = 0.dp, bottomColumnVisible = true),
        )
        // Hidden column falls back to 16.dp + extraBottomPadding
        assertEquals(
            16.dp,
            computeHudBottomClearance(measuredBottomHudHeight = 140.dp, bottomColumnVisible = false),
        )
        assertEquals(
            28.dp,
            computeHudBottomClearance(
                measuredBottomHudHeight = 140.dp,
                bottomColumnVisible = false,
                extraBottomPadding = 12.dp,
            ),
        )
        // Live captions stacked above chat bar expands clearance dynamically with 8.dp gutter
        assertEquals(
            144.dp,
            computeHudBottomClearance(measuredBottomHudHeight = 136.dp, bottomColumnVisible = true),
        )
        // Large font scale expands clearance further without overlap
        assertEquals(
            180.dp,
            computeHudBottomClearance(measuredBottomHudHeight = 172.dp, bottomColumnVisible = true),
        )
    }

    @Test
    fun computeRadialMenuAnchorClampsInsideSafeDrawingInsets() {
        val margin = RADIAL_PIE_VIEWPORT_MARGIN_DP
        val width = 412f
        val height = 915f
        val safeLeft = 40f
        val safeTop = 64f
        val safeRight = 24f
        val safeBottom = 48f

        val (topLeftX, topLeftY) = computeRadialMenuAnchor(
            tapXPx = 5f,
            tapYPx = 5f,
            viewportWidthPx = width,
            viewportHeightPx = height,
            marginPx = margin,
            safeLeftPx = safeLeft,
            safeTopPx = safeTop,
            safeRightPx = safeRight,
            safeBottomPx = safeBottom,
        )
        assertEquals(safeLeft + margin, topLeftX, 0.01f)
        assertEquals(safeTop + margin, topLeftY, 0.01f)

        val (botRightX, botRightY) = computeRadialMenuAnchor(
            tapXPx = width,
            tapYPx = height,
            viewportWidthPx = width,
            viewportHeightPx = height,
            marginPx = margin,
            safeLeftPx = safeLeft,
            safeTopPx = safeTop,
            safeRightPx = safeRight,
            safeBottomPx = safeBottom,
        )
        assertEquals(width - safeRight - margin, botRightX, 0.01f)
        assertEquals(height - safeBottom - margin, botRightY, 0.01f)
    }
}
