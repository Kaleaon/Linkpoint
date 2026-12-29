package app.linkpoint.viewer.ui

import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM unit tests verifying that [resolveAvatarComplexityColors] enforces WCAG 2.2 Level AA
 * contrast across all 64 canonical palettes for both primary (within-limit) and secondary
 * (above-limit) states on all host surfaces (`surfaceContainer`, `surfaceContainerLow`, and
 * `surface`).
 */
class AvatarComplexityContrastTest {

    @Test
    fun allCanonicalPalettesMeetWcagAaContrastAcrossHostSurfaces() {
        assertEquals(64, Palettes.ALL.size)
        for (palette in Palettes.ALL) {
            val scheme = buildLinkpointColorScheme(palette)
            val hostSurfaces = listOf(
                "surfaceContainer" to scheme.surfaceContainer,
                "surfaceContainerLow" to scheme.surfaceContainerLow,
                "surface" to scheme.surface,
            )
            for ((surfaceName, hostSurface) in hostSurfaces) {
                for (isAboveLimit in listOf(false, true)) {
                    val stateLabel = if (isAboveLimit) "secondary/aboveLimit" else "primary/withinLimit"
                    val tag = "${palette.key} [$surfaceName, $stateLabel]"
                    val colors = resolveAvatarComplexityColors(
                        colorScheme = scheme,
                        isAboveLimit = isAboveLimit,
                        containerSurface = hostSurface,
                    )

                    val expectedBg = ColorContrast.blend(hostSurface, colors.badgeAccent, 0.15f)
                    assertEquals(
                        "$tag effectiveBadgeBackground should match blended container color",
                        expectedBg,
                        colors.effectiveBadgeBackground,
                    )

                    val textRatio = ColorContrast.contrastRatio(
                        colors.badgeTextColor,
                        colors.effectiveBadgeBackground,
                    )
                    assertTrue(
                        "$tag badge text contrast was $textRatio (< ${ColorContrast.WCAG_AA_TEXT})",
                        textRatio >= ColorContrast.WCAG_AA_TEXT,
                    )

                    val compositedBg = ColorContrast.compositeOver(colors.badgeContainerColor, hostSurface)
                    val compositedTextRatio = ColorContrast.contrastRatio(
                        colors.badgeTextColor,
                        compositedBg,
                    )
                    assertTrue(
                        "$tag badge text contrast vs composited bg was $compositedTextRatio (< ${ColorContrast.WCAG_AA_TEXT})",
                        compositedTextRatio >= ColorContrast.WCAG_AA_TEXT,
                    )

                    val borderSurfaceRatio = ColorContrast.contrastRatio(
                        colors.badgeBorderColor,
                        hostSurface,
                    )
                    assertTrue(
                        "$tag badge border vs $surfaceName contrast was $borderSurfaceRatio (< ${ColorContrast.WCAG_AA_CHROME})",
                        borderSurfaceRatio >= ColorContrast.WCAG_AA_CHROME,
                    )

                    val borderInnerRatio = ColorContrast.contrastRatio(
                        colors.badgeBorderColor,
                        colors.effectiveBadgeBackground,
                    )
                    assertTrue(
                        "$tag badge border vs badge background contrast was $borderInnerRatio (< ${ColorContrast.WCAG_AA_CHROME})",
                        borderInnerRatio >= ColorContrast.WCAG_AA_CHROME,
                    )

                    assertEquals(
                        "$tag ceiling marker must remain fully opaque",
                        1f,
                        colors.ceilingMarkerColor.alpha,
                        0f,
                    )

                    val markerRatio = ColorContrast.contrastRatio(
                        colors.ceilingMarkerColor,
                        colors.badgeAccent,
                    )
                    assertTrue(
                        "$tag ceiling marker contrast was $markerRatio (< ${ColorContrast.WCAG_AA_CHROME})",
                        markerRatio >= ColorContrast.WCAG_AA_CHROME,
                    )
                }
            }
        }
    }

    @Test
    fun previouslyFailingPalettesMeetWcagAaThresholds() {
        val regressionPalettes = listOf("liquid_glass", "aero", "emerald")
        for (key in regressionPalettes) {
            val scheme = buildLinkpointColorScheme(Palettes.byKey(key))
            for (isAboveLimit in listOf(false, true)) {
                val colors = resolveAvatarComplexityColors(
                    colorScheme = scheme,
                    isAboveLimit = isAboveLimit,
                    containerSurface = scheme.surfaceContainer,
                )
                assertTrue(
                    "$key (isAboveLimit=$isAboveLimit) badge text must meet 4.5:1",
                    ColorContrast.contrastRatio(colors.badgeTextColor, colors.effectiveBadgeBackground) >= ColorContrast.WCAG_AA_TEXT,
                )
                assertTrue(
                    "$key (isAboveLimit=$isAboveLimit) ceiling marker must meet 3.0:1",
                    ColorContrast.contrastRatio(colors.ceilingMarkerColor, colors.badgeAccent) >= ColorContrast.WCAG_AA_CHROME,
                )
            }
        }
    }
}
