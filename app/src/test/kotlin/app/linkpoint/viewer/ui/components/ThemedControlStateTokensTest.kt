package app.linkpoint.viewer.ui.components

import androidx.compose.ui.graphics.Color
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.theme.buildLinkpointColorScheme
import app.linkpoint.viewer.theme.buildLinkpointExtraColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exhaustive pure-Kotlin JVM contract tests for [ThemedControlStateTokens] across all
 * 64 [Palettes.ALL] × 21 [LayoutPacks.ALL] (1,344 theme combinations).
 */
class ThemedControlStateTokensTest {

    @Test
    fun stateTokensMeetContrastAndNonTransparentContainerContractsAcrossAll64PalettesAnd21LayoutPacks() {
        assertEquals("Expected all 64 canonical palettes", 64, Palettes.ALL.size)
        assertEquals("Expected all 21 canonical layout packs", 21, LayoutPacks.ALL.size)

        for (palette in Palettes.ALL) {
            for (layout in LayoutPacks.ALL) {
                val cs = buildLinkpointColorScheme(palette, layout)
                val lp = buildLinkpointExtraColors(palette, layout)
                val look = LookResolver.resolve(layout, cs, lp)
                val tokens = ThemedControlStateTokens.resolve(look, cs)
                val ctx = "${palette.key}/${layout.key}"

                val surfaceOpaque = cs.surface.copy(alpha = 1f)
                val cardSurfaceOpaque = if (look.cardSurface.alpha < 1f) {
                    ColorContrast.blend(surfaceOpaque, look.cardSurface, look.cardSurface.alpha)
                } else {
                    look.cardSurface.copy(alpha = 1f)
                }
                val dropdownBaseSurface = if (look.panelSurface.alpha < 1f) {
                    ColorContrast.blend(surfaceOpaque, look.panelSurface, look.panelSurface.alpha)
                } else {
                    look.panelSurface.copy(alpha = 1f)
                }

                // Shared disabled alpha aligns with SkinSwitchIndicator / SkinCheckboxIndicator / SkinRadioIndicator.
                assertEquals("$ctx disabledAlpha", 0.45f, tokens.disabledAlpha, 0.0001f)

                // Error and disabled containers must never fall back to Color.Transparent.
                assertNotEquals("$ctx errorContainerColor must not be transparent", Color.Transparent, tokens.errorContainerColor)
                assertEquals("$ctx errorContainerColor must be opaque", 1f, tokens.errorContainerColor.alpha, 0.0001f)
                assertNotEquals("$ctx disabledContainerColor must not be transparent", Color.Transparent, tokens.disabledContainerColor)
                assertEquals("$ctx disabledContainerColor must be opaque", 1f, tokens.disabledContainerColor.alpha, 0.0001f)

                // Error state WCAG AA contrast targets.
                assertTrue(
                    "$ctx errorTextColor contrast < 4.5",
                    ColorContrast.contrastRatio(tokens.errorTextColor, tokens.errorContainerColor) >= ColorContrast.WCAG_AA_TEXT,
                )
                assertTrue(
                    "$ctx errorPlaceholderColor contrast < 4.5",
                    ColorContrast.contrastRatio(tokens.errorPlaceholderColor, tokens.errorContainerColor) >= ColorContrast.WCAG_AA_TEXT,
                )
                assertTrue(
                    "$ctx errorLabelColor contrast < 4.5",
                    ColorContrast.contrastRatio(tokens.errorLabelColor, tokens.errorContainerColor) >= ColorContrast.WCAG_AA_TEXT,
                )
                assertTrue(
                    "$ctx errorBorderColor contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.errorBorderColor, tokens.errorContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx errorLeadingIconColor contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.errorLeadingIconColor, tokens.errorContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx errorTrailingIconColor contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.errorTrailingIconColor, tokens.errorContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx errorCursorColor contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.errorCursorColor, tokens.errorContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx errorSupportingTextColor vs surface contrast < 4.5",
                    ColorContrast.contrastRatio(tokens.errorSupportingTextColor, surfaceOpaque) >= ColorContrast.WCAG_AA_TEXT,
                )
                assertTrue(
                    "$ctx errorSupportingTextColor vs cardSurface contrast < 4.5",
                    ColorContrast.contrastRatio(tokens.errorSupportingTextColor, cardSurfaceOpaque) >= ColorContrast.WCAG_AA_TEXT,
                )

                // Disabled state legibility & distinguishable border targets.
                assertTrue(
                    "$ctx disabledTextColor contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.disabledTextColor, tokens.disabledContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx disabledPlaceholderColor contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.disabledPlaceholderColor, tokens.disabledContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx disabledLabelColor contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.disabledLabelColor, tokens.disabledContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx disabledLeadingIconColor contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.disabledLeadingIconColor, tokens.disabledContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx disabledTrailingIconColor contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.disabledTrailingIconColor, tokens.disabledContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx disabledBorderColor contrast < 2.0",
                    ColorContrast.contrastRatio(tokens.disabledBorderColor, tokens.disabledContainerColor) >= 2.0,
                )
                assertTrue(
                    "$ctx disabledSupportingTextColor vs surface contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.disabledSupportingTextColor, surfaceOpaque) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx disabledSupportingTextColor vs cardSurface contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.disabledSupportingTextColor, cardSurfaceOpaque) >= ColorContrast.WCAG_AA_CHROME,
                )

                // Dropdown selected & disabled state tokens.
                assertEquals("$ctx dropdownSelectedContainerColor must be opaque", 1f, tokens.dropdownSelectedContainerColor.alpha, 0.0001f)
                assertNotEquals(
                    "$ctx dropdownSelectedContainerColor must differ from panelSurface",
                    dropdownBaseSurface,
                    tokens.dropdownSelectedContainerColor,
                )
                assertTrue(
                    "$ctx dropdownSelectedContainerColor vs panelSurface contrast < 1.15",
                    ColorContrast.contrastRatio(tokens.dropdownSelectedContainerColor, dropdownBaseSurface) >= 1.15,
                )
                assertTrue(
                    "$ctx dropdownSelectedContentColor vs selected container contrast < 4.5",
                    ColorContrast.contrastRatio(tokens.dropdownSelectedContentColor, tokens.dropdownSelectedContainerColor) >= ColorContrast.WCAG_AA_TEXT,
                )
                assertTrue(
                    "$ctx dropdownSelectedIconColor vs selected container contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.dropdownSelectedIconColor, tokens.dropdownSelectedContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx dropdownUnselectedContentColor vs panelSurface contrast < 4.5",
                    ColorContrast.contrastRatio(tokens.dropdownUnselectedContentColor, dropdownBaseSurface) >= ColorContrast.WCAG_AA_TEXT,
                )
                assertTrue(
                    "$ctx dropdownDisabledContentColor vs panelSurface contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.dropdownDisabledContentColor, dropdownBaseSurface) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx dropdownSelectedDisabledContentColor vs selected container contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.dropdownSelectedDisabledContentColor, tokens.dropdownSelectedContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )

                // Button disabled tokens across PRIMARY, TONAL, OUTLINED, and TEXT variants.
                assertNotEquals("$ctx buttonPrimaryDisabledContainerColor must not be transparent", Color.Transparent, tokens.buttonPrimaryDisabledContainerColor)
                assertEquals("$ctx buttonPrimaryDisabledContainerColor must be opaque", 1f, tokens.buttonPrimaryDisabledContainerColor.alpha, 0.0001f)
                assertTrue(
                    "$ctx buttonPrimaryDisabledContentColor contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.buttonPrimaryDisabledContentColor, tokens.buttonPrimaryDisabledContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )

                assertNotEquals("$ctx buttonTonalDisabledContainerColor must not be transparent", Color.Transparent, tokens.buttonTonalDisabledContainerColor)
                assertEquals("$ctx buttonTonalDisabledContainerColor must be opaque", 1f, tokens.buttonTonalDisabledContainerColor.alpha, 0.0001f)
                assertTrue(
                    "$ctx buttonTonalDisabledContentColor contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.buttonTonalDisabledContentColor, tokens.buttonTonalDisabledContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )

                assertEquals("$ctx buttonOutlinedDisabledContainerColor must be transparent", Color.Transparent, tokens.buttonOutlinedDisabledContainerColor)
                assertTrue(
                    "$ctx buttonOutlinedDisabledContentColor vs surface contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.buttonOutlinedDisabledContentColor, surfaceOpaque) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx buttonOutlinedDisabledContentColor vs cardSurface contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.buttonOutlinedDisabledContentColor, cardSurfaceOpaque) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx buttonOutlinedDisabledBorderColor vs surface contrast < 2.0",
                    ColorContrast.contrastRatio(tokens.buttonOutlinedDisabledBorderColor, surfaceOpaque) >= 2.0,
                )
                assertTrue(
                    "$ctx buttonOutlinedDisabledBorderColor vs cardSurface contrast < 2.0",
                    ColorContrast.contrastRatio(tokens.buttonOutlinedDisabledBorderColor, cardSurfaceOpaque) >= 2.0,
                )

                assertEquals("$ctx buttonTextDisabledContainerColor must be transparent", Color.Transparent, tokens.buttonTextDisabledContainerColor)
                assertTrue(
                    "$ctx buttonTextDisabledContentColor vs surface contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.buttonTextDisabledContentColor, surfaceOpaque) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx buttonTextDisabledContentColor vs cardSurface contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.buttonTextDisabledContentColor, cardSurfaceOpaque) >= ColorContrast.WCAG_AA_CHROME,
                )

                // Chip disabled tokens for inactive and selected states.
                assertNotEquals("$ctx chipDisabledContainerColor must not be transparent", Color.Transparent, tokens.chipDisabledContainerColor)
                assertEquals("$ctx chipDisabledContainerColor must be opaque", 1f, tokens.chipDisabledContainerColor.alpha, 0.0001f)
                assertTrue(
                    "$ctx chipDisabledContentColor contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.chipDisabledContentColor, tokens.chipDisabledContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx chipDisabledBorderColor contrast < 2.0",
                    ColorContrast.contrastRatio(tokens.chipDisabledBorderColor, tokens.chipDisabledContainerColor) >= 2.0,
                )

                assertNotEquals("$ctx chipDisabledSelectedContainerColor must not be transparent", Color.Transparent, tokens.chipDisabledSelectedContainerColor)
                assertEquals("$ctx chipDisabledSelectedContainerColor must be opaque", 1f, tokens.chipDisabledSelectedContainerColor.alpha, 0.0001f)
                assertTrue(
                    "$ctx chipDisabledSelectedContentColor contrast < 3.0",
                    ColorContrast.contrastRatio(tokens.chipDisabledSelectedContentColor, tokens.chipDisabledSelectedContainerColor) >= ColorContrast.WCAG_AA_CHROME,
                )
                assertTrue(
                    "$ctx chipDisabledSelectedBorderColor contrast < 2.0",
                    ColorContrast.contrastRatio(tokens.chipDisabledSelectedBorderColor, tokens.chipDisabledSelectedContainerColor) >= 2.0,
                )
            }
        }
    }
}
