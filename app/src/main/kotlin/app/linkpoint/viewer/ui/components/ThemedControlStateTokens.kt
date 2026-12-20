package app.linkpoint.viewer.ui.components

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.ResolvedLook

/**
 * Contrast-verified error, disabled, and selected state tokens derived from [ResolvedLook]
 * and Material 3 [ColorScheme].
 *
 * Pure Kotlin / Compose Color math with zero Android framework calls so it can be
 * exhaustively unit-tested across all 64 palettes × 21 layout packs on the JVM.
 */
data class ThemedControlStateTokens(
    val errorContainerColor: Color,
    val errorBorderColor: Color,
    val errorLabelColor: Color,
    val errorTextColor: Color,
    val errorPlaceholderColor: Color,
    val errorLeadingIconColor: Color,
    val errorTrailingIconColor: Color,
    val errorSupportingTextColor: Color,
    val errorCursorColor: Color,
    val disabledContainerColor: Color,
    val disabledBorderColor: Color,
    val disabledLabelColor: Color,
    val disabledTextColor: Color,
    val disabledPlaceholderColor: Color,
    val disabledLeadingIconColor: Color,
    val disabledTrailingIconColor: Color,
    val disabledSupportingTextColor: Color,
    val dropdownSelectedContainerColor: Color,
    val dropdownSelectedContentColor: Color,
    val dropdownSelectedIconColor: Color,
    val dropdownUnselectedContentColor: Color,
    val dropdownDisabledContentColor: Color,
    val dropdownSelectedDisabledContentColor: Color,
    val buttonPrimaryDisabledContainerColor: Color,
    val buttonPrimaryDisabledContentColor: Color,
    val buttonTonalDisabledContainerColor: Color,
    val buttonTonalDisabledContentColor: Color,
    val buttonOutlinedDisabledContainerColor: Color,
    val buttonOutlinedDisabledContentColor: Color,
    val buttonOutlinedDisabledBorderColor: Color,
    val buttonTextDisabledContainerColor: Color,
    val buttonTextDisabledContentColor: Color,
    val chipDisabledContainerColor: Color,
    val chipDisabledContentColor: Color,
    val chipDisabledBorderColor: Color,
    val chipDisabledSelectedContainerColor: Color,
    val chipDisabledSelectedContentColor: Color,
    val chipDisabledSelectedBorderColor: Color,
    val disabledAlpha: Float = DISABLED_ALPHA,
) {
    companion object {
        /**
         * Shared disabled opacity aligned with [SkinSwitchIndicator], [SkinCheckboxIndicator],
         * and [SkinRadioIndicator] so disabled controls and custom clickable rows dim consistently
         * while staying legible on dark, light, high-contrast, and translucent layout packs.
         */
        const val DISABLED_ALPHA: Float = 0.45f

        private const val DISABLED_BORDER_MIN_CONTRAST: Double = 2.0
        private const val DROPDOWN_SELECTED_MIN_CONTRAST: Double = 1.15

        fun resolve(look: ResolvedLook, colorScheme: ColorScheme): ThemedControlStateTokens {
            val surfaceOpaque = colorScheme.surface.copy(alpha = 1f)
            val cardSurfaceOpaque = if (look.cardSurface.alpha < 1f) {
                ColorContrast.blend(surfaceOpaque, look.cardSurface, look.cardSurface.alpha)
            } else {
                look.cardSurface.copy(alpha = 1f)
            }

            // Text field error tokens: keep the themed inputContainer fill and ensure contrast.
            val errorContainerColor = if (look.inputContainer.alpha < 1f) {
                ColorContrast.blend(cardSurfaceOpaque, look.inputContainer, look.inputContainer.alpha)
            } else {
                look.inputContainer
            }
            val errorBorderColor = ColorContrast.ensureMinContrast(
                fg = colorScheme.error,
                bg = errorContainerColor,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )
            val errorLabelColor = ColorContrast.ensureMinContrast(
                fg = colorScheme.error,
                bg = errorContainerColor,
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )
            val errorTextColor = ColorContrast.ensureMinContrast(
                fg = look.inputTextColor,
                bg = errorContainerColor,
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )
            val errorPlaceholderColor = ColorContrast.ensureMinContrast(
                fg = look.inputPlaceholderColor,
                bg = errorContainerColor,
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )
            val errorSupportingTextColor = ColorContrast.ensureMinContrastAgainstBoth(
                fg = colorScheme.error,
                bg1 = cardSurfaceOpaque,
                bg2 = surfaceOpaque,
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )

            // Text field disabled tokens: keep a non-transparent muted fill and legible content.
            val disabledContainerColor = ColorContrast.blend(
                errorContainerColor,
                colorScheme.surfaceVariant.copy(alpha = 1f),
                0.25f,
            )
            val disabledBorderColor = ColorContrast.ensureMinContrast(
                fg = ColorContrast.blend(look.inputUnfocusedBorder, disabledContainerColor, 0.30f),
                bg = disabledContainerColor,
                minRatio = DISABLED_BORDER_MIN_CONTRAST,
            )
            val disabledTextColor = ColorContrast.ensureMinContrast(
                fg = ColorContrast.blend(look.inputTextColor, disabledContainerColor, 0.32f),
                bg = disabledContainerColor,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )
            val disabledPlaceholderColor = ColorContrast.ensureMinContrast(
                fg = ColorContrast.blend(look.inputPlaceholderColor, disabledContainerColor, 0.32f),
                bg = disabledContainerColor,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )
            val disabledSupportingTextColor = ColorContrast.ensureMinContrastAgainstBoth(
                fg = ColorContrast.blend(colorScheme.onSurfaceVariant, surfaceOpaque, 0.30f),
                bg1 = cardSurfaceOpaque,
                bg2 = surfaceOpaque,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )

            // Dropdown item selection & disabled tokens over look.panelSurface.
            val dropdownBaseSurface = if (look.panelSurface.alpha < 1f) {
                ColorContrast.blend(surfaceOpaque, look.panelSurface, look.panelSurface.alpha)
            } else {
                look.panelSurface.copy(alpha = 1f)
            }
            val primaryContainerTint = ColorContrast.blend(
                dropdownBaseSurface,
                colorScheme.primaryContainer.copy(alpha = 1f),
                0.65f,
            )
            val dropdownSelectedContainerColor =
                if (ColorContrast.contrastRatio(primaryContainerTint, dropdownBaseSurface) >= DROPDOWN_SELECTED_MIN_CONTRAST) {
                    primaryContainerTint
                } else {
                    val primaryTint = ColorContrast.blend(
                        dropdownBaseSurface,
                        colorScheme.primary.copy(alpha = 1f),
                        0.24f,
                    )
                    if (ColorContrast.contrastRatio(primaryTint, dropdownBaseSurface) >= DROPDOWN_SELECTED_MIN_CONTRAST) {
                        primaryTint
                    } else {
                        ColorContrast.ensureMinContrast(
                            fg = primaryTint,
                            bg = dropdownBaseSurface,
                            minRatio = DROPDOWN_SELECTED_MIN_CONTRAST,
                        )
                    }
                }
            val dropdownSelectedContentColor = ColorContrast.bestOnColor(
                container = dropdownSelectedContainerColor,
                preferred = colorScheme.onPrimaryContainer,
                alternate = colorScheme.onSurface,
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )
            val dropdownSelectedIconColor = ColorContrast.bestOnColor(
                container = dropdownSelectedContainerColor,
                preferred = colorScheme.primary,
                alternate = dropdownSelectedContentColor,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )
            val dropdownUnselectedContentColor = ColorContrast.bestOnColor(
                container = dropdownBaseSurface,
                preferred = colorScheme.onSurface,
                alternate = null,
                minRatio = ColorContrast.WCAG_AA_TEXT,
            )
            val dropdownDisabledContentColor = ColorContrast.ensureMinContrast(
                fg = ColorContrast.blend(dropdownUnselectedContentColor, dropdownBaseSurface, 0.35f),
                bg = dropdownBaseSurface,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )
            val dropdownSelectedDisabledContentColor = ColorContrast.ensureMinContrast(
                fg = ColorContrast.blend(dropdownSelectedContentColor, dropdownSelectedContainerColor, 0.35f),
                bg = dropdownSelectedContainerColor,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )

            // Button disabled tokens across PRIMARY, TONAL, OUTLINED, and TEXT variants.
            val primaryBaseContainer = if (look.primaryButtonContainer.alpha < 1f) {
                ColorContrast.blend(cardSurfaceOpaque, look.primaryButtonContainer, look.primaryButtonContainer.alpha)
            } else {
                look.primaryButtonContainer.copy(alpha = 1f)
            }
            val buttonPrimaryDisabledContainerColor = ColorContrast.blend(
                cardSurfaceOpaque,
                primaryBaseContainer,
                DISABLED_ALPHA,
            )
            val buttonPrimaryDisabledContentColor = ColorContrast.ensureMinContrast(
                fg = ColorContrast.blend(look.primaryButtonContent, buttonPrimaryDisabledContainerColor, 0.32f),
                bg = buttonPrimaryDisabledContainerColor,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )

            val tonalBaseContainer = if (look.tonalButtonContainer.alpha < 1f) {
                ColorContrast.blend(cardSurfaceOpaque, look.tonalButtonContainer, look.tonalButtonContainer.alpha)
            } else {
                look.tonalButtonContainer.copy(alpha = 1f)
            }
            val buttonTonalDisabledContainerColor = ColorContrast.blend(
                cardSurfaceOpaque,
                tonalBaseContainer,
                DISABLED_ALPHA,
            )
            val buttonTonalDisabledContentColor = ColorContrast.ensureMinContrast(
                fg = ColorContrast.blend(look.tonalButtonContent, buttonTonalDisabledContainerColor, 0.32f),
                bg = buttonTonalDisabledContainerColor,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )

            val buttonOutlinedDisabledContainerColor = Color.Transparent
            val buttonOutlinedDisabledContentColor = ColorContrast.ensureMinContrastAgainstBoth(
                fg = ColorContrast.blend(look.outlinedButtonContent, surfaceOpaque, 0.32f),
                bg1 = cardSurfaceOpaque,
                bg2 = surfaceOpaque,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )
            val buttonOutlinedDisabledBorderColor = ColorContrast.ensureMinContrastAgainstBoth(
                fg = ColorContrast.blend(look.outlinedButtonBorder, surfaceOpaque, 0.35f),
                bg1 = cardSurfaceOpaque,
                bg2 = surfaceOpaque,
                minRatio = DISABLED_BORDER_MIN_CONTRAST,
            )

            val buttonTextDisabledContainerColor = Color.Transparent
            val buttonTextDisabledContentColor = ColorContrast.ensureMinContrastAgainstBoth(
                fg = ColorContrast.blend(look.textButtonContent, surfaceOpaque, 0.32f),
                bg1 = cardSurfaceOpaque,
                bg2 = surfaceOpaque,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )

            // Chip disabled tokens for inactive and selected states.
            val chipInactiveBaseContainer = if (look.chipInactiveContainer.alpha < 1f) {
                ColorContrast.blend(cardSurfaceOpaque, look.chipInactiveContainer, look.chipInactiveContainer.alpha)
            } else {
                look.chipInactiveContainer.copy(alpha = 1f)
            }
            val chipDisabledContainerColor = ColorContrast.blend(
                cardSurfaceOpaque,
                chipInactiveBaseContainer,
                DISABLED_ALPHA,
            )
            val chipDisabledContentColor = ColorContrast.ensureMinContrast(
                fg = ColorContrast.blend(look.chipInactiveContent, chipDisabledContainerColor, 0.32f),
                bg = chipDisabledContainerColor,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )
            val chipDisabledBorderColor = ColorContrast.ensureMinContrast(
                fg = ColorContrast.blend(look.chipBorderColor, chipDisabledContainerColor, 0.35f),
                bg = chipDisabledContainerColor,
                minRatio = DISABLED_BORDER_MIN_CONTRAST,
            )

            val chipActiveBaseContainer = if (look.chipActiveContainer.alpha < 1f) {
                ColorContrast.blend(cardSurfaceOpaque, look.chipActiveContainer, look.chipActiveContainer.alpha)
            } else {
                look.chipActiveContainer.copy(alpha = 1f)
            }
            val chipDisabledSelectedContainerColor = ColorContrast.blend(
                cardSurfaceOpaque,
                chipActiveBaseContainer,
                DISABLED_ALPHA,
            )
            val chipDisabledSelectedContentColor = ColorContrast.ensureMinContrast(
                fg = ColorContrast.blend(look.chipActiveContent, chipDisabledSelectedContainerColor, 0.32f),
                bg = chipDisabledSelectedContainerColor,
                minRatio = ColorContrast.WCAG_AA_CHROME,
            )
            val chipDisabledSelectedBorderColor = ColorContrast.ensureMinContrast(
                fg = ColorContrast.blend(chipActiveBaseContainer, chipDisabledSelectedContainerColor, 0.35f),
                bg = chipDisabledSelectedContainerColor,
                minRatio = DISABLED_BORDER_MIN_CONTRAST,
            )

            return ThemedControlStateTokens(
                errorContainerColor = errorContainerColor,
                errorBorderColor = errorBorderColor,
                errorLabelColor = errorLabelColor,
                errorTextColor = errorTextColor,
                errorPlaceholderColor = errorPlaceholderColor,
                errorLeadingIconColor = errorBorderColor,
                errorTrailingIconColor = errorBorderColor,
                errorSupportingTextColor = errorSupportingTextColor,
                errorCursorColor = errorBorderColor,
                disabledContainerColor = disabledContainerColor,
                disabledBorderColor = disabledBorderColor,
                disabledLabelColor = disabledPlaceholderColor,
                disabledTextColor = disabledTextColor,
                disabledPlaceholderColor = disabledPlaceholderColor,
                disabledLeadingIconColor = disabledPlaceholderColor,
                disabledTrailingIconColor = disabledPlaceholderColor,
                disabledSupportingTextColor = disabledSupportingTextColor,
                dropdownSelectedContainerColor = dropdownSelectedContainerColor,
                dropdownSelectedContentColor = dropdownSelectedContentColor,
                dropdownSelectedIconColor = dropdownSelectedIconColor,
                dropdownUnselectedContentColor = dropdownUnselectedContentColor,
                dropdownDisabledContentColor = dropdownDisabledContentColor,
                dropdownSelectedDisabledContentColor = dropdownSelectedDisabledContentColor,
                buttonPrimaryDisabledContainerColor = buttonPrimaryDisabledContainerColor,
                buttonPrimaryDisabledContentColor = buttonPrimaryDisabledContentColor,
                buttonTonalDisabledContainerColor = buttonTonalDisabledContainerColor,
                buttonTonalDisabledContentColor = buttonTonalDisabledContentColor,
                buttonOutlinedDisabledContainerColor = buttonOutlinedDisabledContainerColor,
                buttonOutlinedDisabledContentColor = buttonOutlinedDisabledContentColor,
                buttonOutlinedDisabledBorderColor = buttonOutlinedDisabledBorderColor,
                buttonTextDisabledContainerColor = buttonTextDisabledContainerColor,
                buttonTextDisabledContentColor = buttonTextDisabledContentColor,
                chipDisabledContainerColor = chipDisabledContainerColor,
                chipDisabledContentColor = chipDisabledContentColor,
                chipDisabledBorderColor = chipDisabledBorderColor,
                chipDisabledSelectedContainerColor = chipDisabledSelectedContainerColor,
                chipDisabledSelectedContentColor = chipDisabledSelectedContentColor,
                chipDisabledSelectedBorderColor = chipDisabledSelectedBorderColor,
                disabledAlpha = DISABLED_ALPHA,
            )
        }
    }
}

/**
 * Applies Linkpoint's shared disabled visual dimming to custom interactive rows and controls
 * without altering TalkBack semantics, focus rings, or touch target sizing.
 */
fun Modifier.themedEnabledState(
    enabled: Boolean,
    disabledAlpha: Float = ThemedControlStateTokens.DISABLED_ALPHA,
): Modifier = if (enabled) this else this.alpha(disabledAlpha)
