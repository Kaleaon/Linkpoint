package app.linkpoint.viewer.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import app.linkpoint.viewer.KeywordHighlightStyle

/**
 * Contrast-verified color tokens for a matched chat keyword alert surface, border,
 * body text, inline keyword span, and non-color alert badge.
 *
 * All surface tokens are opaque composited colors computed via [ColorContrast.blend]
 * so WCAG 2.2 AA contrast ratios (>= 4.5:1 text, >= 3.0:1 borders and icons) hold
 * deterministically across every Linkpoint palette and layout pack.
 */
@Immutable
data class ResolvedKeywordAlertStyle(
    val rawAccent: Color,
    val bubbleSurface: Color,
    val historicalBubbleSurface: Color,
    val bubbleBorder: Color,
    val historicalBubbleBorder: Color,
    val bodyText: Color,
    val historicalBodyText: Color,
    val spanBackground: Color,
    val spanForeground: Color,
    val badgeContainer: Color,
    val badgeBorder: Color,
    val badgeContent: Color,
    val accentIcon: Color,
    val chipAccent: Color,
)

/**
 * Pure-Kotlin WCAG 2.2 AA style resolver for custom chat keyword alerts.
 *
 * Contains zero Android framework imports so JVM unit tests can exhaustively verify
 * every [KeywordHighlightStyle] across all palettes and layout packs.
 */
object KeywordAlertStyleResolver {
    const val BUBBLE_TINT_ALPHA: Float = 0.14f
    const val HISTORICAL_BUBBLE_TINT_ALPHA: Float = 0.08f
    const val SPAN_TINT_ALPHA: Float = 0.14f
    const val BADGE_TINT_ALPHA: Float = 0.20f

    /** Returns the unadjusted palette accent slot for [style]. */
    fun rawAccent(
        style: KeywordHighlightStyle,
        colorScheme: ColorScheme,
        linkpointColors: LinkpointColors,
    ): Color = when (style) {
        KeywordHighlightStyle.AMBER -> linkpointColors.warn
        KeywordHighlightStyle.PRIMARY -> colorScheme.primary
        KeywordHighlightStyle.TERTIARY -> colorScheme.tertiary
        KeywordHighlightStyle.ERROR -> colorScheme.error
    }

    /**
     * Resolves contrast-verified keyword alert tokens for [style] against [baseSurface]
     * using the active [colorScheme] and [linkpointColors].
     */
    fun resolve(
        style: KeywordHighlightStyle,
        colorScheme: ColorScheme,
        linkpointColors: LinkpointColors,
        baseSurface: Color = colorScheme.surfaceContainer,
    ): ResolvedKeywordAlertStyle = resolveFromAccent(
        rawAccent = rawAccent(style, colorScheme, linkpointColors),
        baseSurface = baseSurface,
        onSurface = colorScheme.onSurface,
    )

    /**
     * Resolves contrast-verified keyword alert tokens from an arbitrary [rawAccent]
     * against [baseSurface] and preferred text color [onSurface].
     */
    fun resolveFromAccent(
        rawAccent: Color,
        baseSurface: Color,
        onSurface: Color,
    ): ResolvedKeywordAlertStyle {
        val opaqueAccent = rawAccent.copy(alpha = 1f)
        val opaqueBase = baseSurface.copy(alpha = 1f)
        val opaqueOnSurface = onSurface.copy(alpha = 1f)
        val fallbackInk = if (ColorContrast.relativeLuminance(opaqueBase) < 0.35) {
            Color.White
        } else {
            Color.Black
        }

        val bubbleSurface = ColorContrast.blend(opaqueBase, opaqueAccent, BUBBLE_TINT_ALPHA)
        val historicalBubbleSurface = ColorContrast.blend(opaqueBase, opaqueAccent, HISTORICAL_BUBBLE_TINT_ALPHA)
        val spanBackground = ColorContrast.blend(bubbleSurface, opaqueAccent, SPAN_TINT_ALPHA)
        val badgeContainer = ColorContrast.blend(bubbleSurface, opaqueAccent, BADGE_TINT_ALPHA)

        val bodyText = ColorContrast.bestOnColor(
            container = bubbleSurface,
            preferred = opaqueOnSurface,
            alternate = fallbackInk,
            minRatio = ColorContrast.WCAG_AA_TEXT,
        )
        val historicalBodyText = ColorContrast.bestOnColor(
            container = historicalBubbleSurface,
            preferred = opaqueOnSurface,
            alternate = fallbackInk,
            minRatio = ColorContrast.WCAG_AA_TEXT,
        )
        val spanForeground = ColorContrast.ensureMinContrast(
            fg = opaqueAccent,
            bg = spanBackground,
            minRatio = ColorContrast.WCAG_AA_TEXT,
        )
        val bubbleBorder = ColorContrast.ensureMinContrastAgainstBoth(
            fg = opaqueAccent,
            bg1 = opaqueBase,
            bg2 = bubbleSurface,
            minRatio = ColorContrast.WCAG_AA_CHROME,
        )
        val historicalBubbleBorder = ColorContrast.ensureMinContrastAgainstBoth(
            fg = opaqueAccent,
            bg1 = opaqueBase,
            bg2 = historicalBubbleSurface,
            minRatio = ColorContrast.WCAG_AA_CHROME,
        )
        val badgeBorder = ColorContrast.ensureMinContrastAgainstBoth(
            fg = opaqueAccent,
            bg1 = bubbleSurface,
            bg2 = badgeContainer,
            minRatio = ColorContrast.WCAG_AA_CHROME,
        )
        val badgeContent = ColorContrast.ensureMinContrast(
            fg = opaqueAccent,
            bg = badgeContainer,
            minRatio = ColorContrast.WCAG_AA_TEXT,
        )
        val accentIcon = ColorContrast.ensureMinContrastAgainstBoth(
            fg = opaqueAccent,
            bg1 = badgeContainer,
            bg2 = bubbleSurface,
            minRatio = ColorContrast.WCAG_AA_CHROME,
        )
        val chipAccent = ColorContrast.ensureMinContrast(
            fg = opaqueAccent,
            bg = opaqueBase,
            minRatio = ColorContrast.WCAG_AA_CHROME,
        )

        return ResolvedKeywordAlertStyle(
            rawAccent = opaqueAccent,
            bubbleSurface = bubbleSurface,
            historicalBubbleSurface = historicalBubbleSurface,
            bubbleBorder = bubbleBorder,
            historicalBubbleBorder = historicalBubbleBorder,
            bodyText = bodyText,
            historicalBodyText = historicalBodyText,
            spanBackground = spanBackground,
            spanForeground = spanForeground,
            badgeContainer = badgeContainer,
            badgeBorder = badgeBorder,
            badgeContent = badgeContent,
            accentIcon = accentIcon,
            chipAccent = chipAccent,
        )
    }
}
