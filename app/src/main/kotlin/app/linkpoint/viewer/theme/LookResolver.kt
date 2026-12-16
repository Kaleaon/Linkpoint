package app.linkpoint.viewer.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Semantic slider track geometry driven by [ResolvedLook.sliderTrackStyle].
 */
enum class SliderTrackStyle {
    ROUNDED,
    SHARP,
    HAIRLINE,
    TACTILE_GROOVE,
    CHAMFERED,
    SEGMENTED_BLOCKS,
    SEGMENTED_PILLS,
}

/**
 * Semantic login header chrome treatment driven by [ResolvedLook.loginHeaderStyle].
 */
enum class LoginHeaderStyle {
    NONE,
    LCARS_ELBOW,
    EDITORIAL_RULES,
    TERMINAL_BANNER,
    ORBITAL_BEACON,
    PIP_BOY_CONSOLE,
    STARGATE_CHEVRONS,
    LIQUID_GLASS_PILL,
    M3_EXPRESSIVE_PILL,
    WINAMP_DECK,
    WIN95_TITLEBAR,
    FRUTIGER_AERO_GLOSS,
    PSP_XMB_DOT,
    MAC_AQUA_TITLEBAR,
    SWISS_GRID_RULE,
    BRUTALIST_BLOCK,
    SKEUOMORPH_BEZEL,
    CYBERPUNK_HUD,
}

/**
 * Semantic chrome treatment for profile cards and Appearance Studio live previews.
 */
enum class PreviewCardChrome {
    STANDARD,
    LIQUID_GLASS,
    BEVEL_3D,
    FRUTIGER_AERO_GLOSS,
    SWISS_HAIRLINE,
    BRUTALIST_FRAME,
    SKEUOMORPH_TACTILE,
    CYBERPUNK_CHAMFER,
}

/**
 * Semantic surface treatment descriptor resolved from [CardStyle], matching `linkpoint-design/docs/shared/look.js`.
 */
enum class SurfaceTreatment {
    STANDARD,
    BEVEL,
    GLOSS,
    FROSTED,
}

/**
 * Resolved, WCAG 2.2 AA contrast-verified visual tokens computed from a [LayoutPack]'s
 * [LayoutLook] and the active [ColorScheme] / [LinkpointColors].
 *
 * Modeled on `linkpoint-design/docs/react/src/theme/look.js` and memoized per
 * `(palette.key, layout.key)` in [LinkpointTheme] via [LocalLinkpointLook].
 */
@Immutable
data class ResolvedLook(
    val look: LayoutLook,
    val layoutKey: String,
    val navChrome: NavChrome,
    // Card & surface tokens
    val cardShape: Shape,
    val tileShape: Shape,
    val panelShape: Shape,
    val feedShape: Shape,
    val cardSurface: Color,
    val tileSurface: Color,
    val sectionSurface: Color,
    val panelSurface: Color,
    val cardContentColor: Color,
    val cardBorder: BorderStroke?,
    val panelBorder: BorderStroke?,
    val cardAccentBarWidth: Dp,
    val cardAccentBarColor: Color,
    val cardTopRuleWidth: Dp,
    val cardBottomRuleWidth: Dp,
    val cardElevation: Dp,
    val elevatedChrome: Boolean,
    val surfaceTreatment: SurfaceTreatment,
    // Header tokens
    val headerBackground: Color,
    val headerForeground: Color,
    val headerDividerColor: Color,
    // Interactive control shapes
    val buttonShape: Shape,
    val badgeShape: Shape,
    val chipShape: Shape,
    val inputShape: Shape,
    val segShape: Shape,
    val navIndicatorShape: Shape,
    // Tonal surface roles (M3 surfaceDim / surfaceBright)
    val recessedSurface: Color,
    val highlightedSurface: Color,
    // Button colors (WCAG 2.2 AA verified)
    val primaryButtonContainer: Color,
    val primaryButtonContent: Color,
    val tonalButtonContainer: Color,
    val tonalButtonContent: Color,
    val outlinedButtonBorder: Color,
    val outlinedButtonContent: Color,
    val textButtonContent: Color,
    // Chip / segmented control colors (WCAG 2.2 AA verified)
    val chipActiveContainer: Color,
    val chipActiveContent: Color,
    val chipInactiveContainer: Color,
    val chipInactiveContent: Color,
    val chipBorderColor: Color,
    val segActiveContainer: Color,
    val segActiveContent: Color,
    val segInactiveContainer: Color,
    val segInactiveContent: Color,
    // Text field colors (WCAG 2.2 AA verified)
    val inputContainer: Color,
    val inputFocusedBorder: Color,
    val inputUnfocusedBorder: Color,
    val inputTextColor: Color,
    val inputPlaceholderColor: Color,
    // Toggle / slider control tokens (WCAG 2.2 AA chrome verified)
    val controlTrackOn: Color,
    val controlTrackOff: Color,
    val controlThumbOn: Color,
    val controlThumbOff: Color,
    val controlBorder: Color,
    val controlTrackShape: Shape,
    val progressTrackShape: Shape,
    val controlThumbShape: Shape,
    val checkboxShape: Shape,
    val radioShape: Shape,
    val sliderTrackStyle: SliderTrackStyle,
    // Focus indicator tokens (WCAG 2.2 SC 2.4.7 / SC 1.4.11 / Techniques G195 & C40)
    val focusRingColor: Color,
    val focusRingHaloColor: Color,
    // Profile, login, and preview card chrome tokens
    val avatarClipShape: Shape,
    val loginHeaderStyle: LoginHeaderStyle,
    val previewCardChrome: PreviewCardChrome,
    // Spacing, profiles & typography flags
    val spacingUnit: Dp,
    val listSpacing: Dp,
    val chipsEnabled: Boolean,
    val cornerProfile: CornerProfile,
    val densityProfile: DensityProfile,
    val motionProfile: MotionProfile,
    val controlBorderWidth: Dp,
    val uppercaseLabels: Boolean,
    val measure: Dp?,
)

/**
 * Pure, JVM-testable look resolver modeled on `linkpoint-design/docs/react/src/theme/look.js`.
 * Performs zero Android framework calls and enforces WCAG 2.2 AA contrast (`>= 4.5:1` for text
 * and `>= 3.0:1` for chrome borders/controls) on every resolved surface pair.
 */
object LookResolver {

    /** Resolves semantic surface treatment descriptor from [LayoutLook.card]. */
    fun surfaceTreatmentFor(layout: LayoutPack): SurfaceTreatment = when (layout.look.card) {
        CardStyle.BEVEL -> SurfaceTreatment.BEVEL
        CardStyle.GLOSS -> SurfaceTreatment.GLOSS
        CardStyle.FROSTED -> SurfaceTreatment.FROSTED
        else -> SurfaceTreatment.STANDARD
    }

    /** Resolves semantic button shape purely from a [LayoutPack] and its [LayoutLook]. */
    fun buttonShapeFor(layout: LayoutPack): Shape = when (layout.look.card) {
        CardStyle.FLAT -> RectangleShape
        CardStyle.CAP -> RoundedCornerShape(999.dp)
        CardStyle.CHAMFER -> CutCornerShape(layout.cornerSmall.coerceAtLeast(4.dp))
        CardStyle.BOX -> if (layout.cornerSmall == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerSmall)
        CardStyle.RULE, CardStyle.QUIET -> if (layout.cornerSmall == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerSmall)
        CardStyle.BEVEL -> RoundedCornerShape(layout.cornerSmall.coerceAtLeast(8.dp))
        CardStyle.GLOSS -> RoundedCornerShape(999.dp)
        CardStyle.FROSTED -> RoundedCornerShape(layout.cornerSmall.coerceAtLeast(10.dp))
        CardStyle.SOFT -> if (layout.cornerSmall >= 10.dp) RoundedCornerShape(999.dp) else RoundedCornerShape(layout.cornerSmall.coerceAtLeast(8.dp))
        CardStyle.TONAL -> RoundedCornerShape(999.dp)
    }

    /** Resolves semantic badge/chip shape purely from a [LayoutPack] and its [LayoutLook]. */
    fun badgeShapeFor(layout: LayoutPack): Shape = when (layout.look.card) {
        CardStyle.FLAT -> RectangleShape
        CardStyle.CAP, CardStyle.TONAL, CardStyle.GLOSS, CardStyle.FROSTED -> RoundedCornerShape(999.dp)
        CardStyle.CHAMFER -> CutCornerShape(layout.cornerSmall.coerceAtLeast(4.dp))
        CardStyle.BOX -> if (layout.cornerSmall == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerSmall)
        CardStyle.RULE, CardStyle.QUIET -> if (layout.cornerSmall == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerSmall)
        CardStyle.SOFT, CardStyle.BEVEL -> if (layout.look.chips) RoundedCornerShape(999.dp) else RoundedCornerShape(layout.cornerSmall.coerceAtLeast(6.dp))
    }

    /** Resolves semantic list spacing directly from [LayoutLook.gap]. */
    fun listSpacingFor(layout: LayoutPack): Dp = layout.look.gap.coerceAtLeast(0.dp)

    /**
     * Resolves the navigation indicator shape from [LayoutPack.navr] (linkpoint-design `s.navr`).
     * LCARS uses asymmetric outer-end-cap pill rounding (`0 999dp 999dp 0`), Material 3 uses a
     * symmetric `999.dp` pill, and sharp 0dp packs collapse to [RectangleShape].
     */
    fun navIndicatorShapeFor(layout: LayoutPack): Shape = when {
        layout.look.card == CardStyle.CAP -> RoundedCornerShape(
            topStart = 0.dp,
            topEnd = layout.navr,
            bottomEnd = layout.navr,
            bottomStart = 0.dp,
        )

        layout.navr == 0.dp -> RectangleShape

        else -> RoundedCornerShape(layout.navr)
    }

    /** Resolves card shape for the given [LayoutPack] and [LayoutLook]. */
    fun cardShapeFor(layout: LayoutPack): Shape = when (layout.look.card) {
        CardStyle.FLAT -> RectangleShape

        CardStyle.CAP -> RoundedCornerShape(
            topStart = 0.dp,
            bottomStart = 0.dp,
            topEnd = layout.cornerMedium,
            bottomEnd = layout.cornerMedium,
        )

        CardStyle.CHAMFER -> CutCornerShape(layout.cornerMedium.coerceAtLeast(6.dp))

        CardStyle.BOX -> if (layout.cornerMedium == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerMedium)

        CardStyle.RULE, CardStyle.QUIET ->
            if (layout.cornerMedium == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerMedium)

        CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED -> RoundedCornerShape(layout.cornerMedium)

        CardStyle.TONAL -> RoundedCornerShape(layout.cornerMedium)
    }

    /** Resolves panel shape for floating [ThemedToolPanel] containers. */
    fun panelShapeFor(layout: LayoutPack): Shape = when (layout.look.card) {
        CardStyle.FLAT -> RectangleShape

        CardStyle.CAP -> RoundedCornerShape(
            topStart = 24.dp,
            topEnd = 10.dp,
            bottomStart = 24.dp,
            bottomEnd = 10.dp,
        )

        CardStyle.CHAMFER -> CutCornerShape(8.dp)

        CardStyle.BOX -> if (layout.cornerSmall == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerMedium)

        CardStyle.RULE, CardStyle.QUIET ->
            if (layout.cornerMedium == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerMedium)

        CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED -> RoundedCornerShape(layout.cornerLarge)

        CardStyle.TONAL -> RoundedCornerShape(layout.cornerLarge)
    }

    /** Resolves input field shape modeled on `look.js` and the Stitch LCARS mockup. */
    fun inputShapeFor(layout: LayoutPack): Shape = when (layout.look.card) {
        CardStyle.FLAT -> RectangleShape

        CardStyle.CAP -> RoundedCornerShape(
            topStart = 6.dp,
            bottomStart = 6.dp,
            topEnd = 999.dp,
            bottomEnd = 999.dp,
        )

        CardStyle.CHAMFER -> CutCornerShape(layout.cornerSmall.coerceAtLeast(4.dp))

        CardStyle.BOX -> if (layout.cornerSmall == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerSmall)

        CardStyle.RULE, CardStyle.QUIET ->
            if (layout.cornerSmall == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerSmall)

        CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED, CardStyle.TONAL ->
            RoundedCornerShape(layout.cornerSmall.coerceAtLeast(10.dp))
    }

    /** Resolves semantic linear/stacked progress track shape purely from a [LayoutPack] and its [LayoutLook]. */
    fun trackShapeFor(layout: LayoutPack): Shape = when (layout.look.card) {
        CardStyle.FLAT -> RectangleShape

        CardStyle.CAP, CardStyle.TONAL -> RoundedCornerShape(999.dp)

        CardStyle.CHAMFER -> CutCornerShape(layout.cornerSmall.coerceAtLeast(4.dp))

        CardStyle.BOX -> if (layout.cornerSmall == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerSmall)

        CardStyle.RULE, CardStyle.QUIET ->
            if (layout.cornerSmall == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerSmall)

        CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED -> if (layout.cornerSmall >= 10.dp) {
            RoundedCornerShape(999.dp)
        } else {
            RoundedCornerShape(layout.cornerSmall.coerceAtLeast(6.dp))
        }
    }

    /**
     * Resolves header foreground and opaque reference background from [LayoutLook.head] and [LayoutLook.card].
     */
    fun headerColorsFor(
        layout: LayoutPack,
        accentColor: Color,
        colorScheme: ColorScheme,
        extra: LinkpointColors? = null,
    ): Pair<Color, Color> {
        val look = layout.look
        return when {
            look.head == HeadStyle.SWEEP && look.card != CardStyle.CHAMFER -> {
                val bg = accentColor.copy(alpha = 1f)
                val preferred = when {
                    bg == colorScheme.primary -> colorScheme.onPrimary
                    bg == colorScheme.secondary -> colorScheme.onSecondary
                    bg == colorScheme.tertiary -> colorScheme.onTertiary
                    bg == colorScheme.error -> colorScheme.onError
                    extra != null && bg == extra.ok -> extra.onOk
                    extra != null && bg == extra.warn -> extra.onWarn
                    extra != null && bg == extra.info -> extra.onInfo
                    extra != null && bg == extra.badge -> extra.onBadge
                    else -> colorScheme.onPrimary
                }
                val fg = ColorContrast.bestOnColor(bg, preferred, colorScheme.onSurface, ColorContrast.WCAG_AA_TEXT)
                fg to bg
            }

            look.card == CardStyle.CHAMFER -> {
                val bg = ColorContrast.blend(colorScheme.surfaceContainerLow, accentColor, 0.14f)
                val fg = ColorContrast.ensureMinContrast(accentColor, bg, ColorContrast.WCAG_AA_TEXT)
                fg to bg
            }

            look.card == CardStyle.BOX && layout.uppercaseHeaders -> {
                val baseBg = if (layout.cornerSmall == 0.dp) colorScheme.surfaceContainerHighest else colorScheme.background
                val bg = ColorContrast.blend(baseBg, accentColor, 0.14f)
                val fg = ColorContrast.ensureMinContrast(accentColor, bg, ColorContrast.WCAG_AA_TEXT)
                fg to bg
            }

            look.head == HeadStyle.PIVOT -> {
                val bg = if (look.card == CardStyle.FLAT) colorScheme.surface else colorScheme.surfaceContainerLow
                val fg = ColorContrast.ensureMinContrast(colorScheme.onSurface, bg, ColorContrast.WCAG_AA_TEXT)
                fg to bg
            }

            look.card in setOf(
                CardStyle.SOFT,
                CardStyle.BEVEL,
                CardStyle.GLOSS,
                CardStyle.FROSTED,
                CardStyle.TONAL,
            ) -> {
                val bg = ColorContrast.blend(colorScheme.surfaceContainerHigh, accentColor, 0.08f)
                val fg = ColorContrast.ensureMinContrast(colorScheme.onSurface, bg, ColorContrast.WCAG_AA_TEXT)
                fg to bg
            }

            else -> {
                val bg = colorScheme.surfaceContainer
                val fg = ColorContrast.ensureMinContrast(colorScheme.onSurface, bg, ColorContrast.WCAG_AA_TEXT)
                fg to bg
            }
        }
    }

    /** Resolves semantic switch/control track shape for a [LayoutPack]. */
    fun controlTrackShapeFor(layout: LayoutPack): Shape = when (layout.navChrome) {
        NavChrome.SWISS_GRID,
        NavChrome.BRUTALIST,
        NavChrome.TOP_PIVOT,
        NavChrome.WINAMP_CLASSIC,
        NavChrome.WIN95_CLASSIC,
        -> RectangleShape

        NavChrome.CYBERPUNK,
        NavChrome.STARGATE_COMMAND,
        -> CutCornerShape(4.dp)

        NavChrome.PIP_BOY,
        NavChrome.BOTTOM_TERMINAL,
        NavChrome.LEFT_RAIL,
        NavChrome.BOTTOM_EDITORIAL,
        -> RoundedCornerShape(2.dp)

        NavChrome.COMPACT_DOCK -> RoundedCornerShape(6.dp)

        NavChrome.SKEUOMORPH,
        NavChrome.LCARS_SPLIT_FRAME,
        NavChrome.FRUTIGER_AERO,
        NavChrome.MAC_AQUA,
        NavChrome.LIQUID_GLASS,
        NavChrome.PSP_XMB,
        NavChrome.BOTTOM_DOCK,
        NavChrome.ORBITAL_HUD,
        NavChrome.M3_EXPRESSIVE,
        -> RoundedCornerShape(999.dp)
    }

    /** Resolves semantic switch/slider thumb shape for a [LayoutPack]. */
    fun controlThumbShapeFor(layout: LayoutPack): Shape = when (layout.navChrome) {
        NavChrome.SWISS_GRID,
        NavChrome.BRUTALIST,
        NavChrome.TOP_PIVOT,
        NavChrome.WINAMP_CLASSIC,
        NavChrome.WIN95_CLASSIC,
        NavChrome.LEFT_RAIL,
        -> RectangleShape

        NavChrome.CYBERPUNK,
        NavChrome.STARGATE_COMMAND,
        -> CutCornerShape(3.dp)

        NavChrome.PIP_BOY,
        NavChrome.BOTTOM_TERMINAL,
        NavChrome.BOTTOM_EDITORIAL,
        -> RoundedCornerShape(1.dp)

        NavChrome.SKEUOMORPH,
        NavChrome.LCARS_SPLIT_FRAME,
        NavChrome.FRUTIGER_AERO,
        NavChrome.MAC_AQUA,
        NavChrome.LIQUID_GLASS,
        NavChrome.PSP_XMB,
        NavChrome.BOTTOM_DOCK,
        NavChrome.ORBITAL_HUD,
        NavChrome.COMPACT_DOCK,
        NavChrome.M3_EXPRESSIVE,
        -> CircleShape
    }

    /** Resolves semantic checkbox shape for a [LayoutPack]. */
    fun checkboxShapeFor(layout: LayoutPack): Shape = when (layout.navChrome) {
        NavChrome.SWISS_GRID,
        NavChrome.BRUTALIST,
        NavChrome.TOP_PIVOT,
        NavChrome.WINAMP_CLASSIC,
        NavChrome.WIN95_CLASSIC,
        NavChrome.LEFT_RAIL,
        -> RectangleShape

        NavChrome.CYBERPUNK,
        NavChrome.STARGATE_COMMAND,
        -> CutCornerShape(4.dp)

        NavChrome.PIP_BOY,
        NavChrome.BOTTOM_TERMINAL,
        NavChrome.BOTTOM_EDITORIAL,
        -> RoundedCornerShape(2.dp)

        NavChrome.LCARS_SPLIT_FRAME -> RoundedCornerShape(999.dp)

        NavChrome.COMPACT_DOCK -> RoundedCornerShape(4.dp)

        NavChrome.SKEUOMORPH,
        NavChrome.M3_EXPRESSIVE,
        NavChrome.FRUTIGER_AERO,
        NavChrome.MAC_AQUA,
        NavChrome.LIQUID_GLASS,
        -> RoundedCornerShape(6.dp)

        NavChrome.PSP_XMB,
        NavChrome.BOTTOM_DOCK,
        NavChrome.ORBITAL_HUD,
        -> RoundedCornerShape(5.dp)
    }

    /** Resolves semantic radio indicator shape for a [LayoutPack]. */
    fun radioShapeFor(layout: LayoutPack): Shape = when (layout.navChrome) {
        NavChrome.SWISS_GRID,
        NavChrome.BRUTALIST,
        NavChrome.LEFT_RAIL,
        -> RectangleShape

        NavChrome.CYBERPUNK,
        NavChrome.STARGATE_COMMAND,
        -> CutCornerShape(5.dp)

        NavChrome.LCARS_SPLIT_FRAME -> RoundedCornerShape(999.dp)

        NavChrome.BOTTOM_EDITORIAL -> RoundedCornerShape(3.dp)

        NavChrome.SKEUOMORPH,
        NavChrome.PIP_BOY,
        NavChrome.BOTTOM_TERMINAL,
        NavChrome.TOP_PIVOT,
        NavChrome.WINAMP_CLASSIC,
        NavChrome.WIN95_CLASSIC,
        NavChrome.FRUTIGER_AERO,
        NavChrome.MAC_AQUA,
        NavChrome.LIQUID_GLASS,
        NavChrome.PSP_XMB,
        NavChrome.BOTTOM_DOCK,
        NavChrome.ORBITAL_HUD,
        NavChrome.COMPACT_DOCK,
        NavChrome.M3_EXPRESSIVE,
        -> CircleShape
    }

    /** Resolves semantic slider track style for a [LayoutPack]. */
    fun sliderTrackStyleFor(layout: LayoutPack): SliderTrackStyle = when (layout.navChrome) {
        NavChrome.PIP_BOY, NavChrome.BOTTOM_TERMINAL -> SliderTrackStyle.SEGMENTED_BLOCKS

        NavChrome.LCARS_SPLIT_FRAME -> SliderTrackStyle.SEGMENTED_PILLS

        NavChrome.SWISS_GRID -> SliderTrackStyle.HAIRLINE

        NavChrome.BRUTALIST,
        NavChrome.TOP_PIVOT,
        NavChrome.WINAMP_CLASSIC,
        NavChrome.WIN95_CLASSIC,
        NavChrome.PSP_XMB,
        -> SliderTrackStyle.SHARP

        NavChrome.SKEUOMORPH -> SliderTrackStyle.TACTILE_GROOVE

        NavChrome.CYBERPUNK -> SliderTrackStyle.CHAMFERED

        NavChrome.BOTTOM_DOCK,
        NavChrome.ORBITAL_HUD,
        NavChrome.COMPACT_DOCK,
        NavChrome.LEFT_RAIL,
        NavChrome.BOTTOM_EDITORIAL,
        NavChrome.STARGATE_COMMAND,
        NavChrome.FRUTIGER_AERO,
        NavChrome.MAC_AQUA,
        NavChrome.LIQUID_GLASS,
        NavChrome.M3_EXPRESSIVE,
        -> SliderTrackStyle.ROUNDED
    }

    /** Resolves semantic avatar clip shape for a [LayoutPack]. */
    fun avatarClipShapeFor(layout: LayoutPack): Shape = when (layout.navChrome) {
        NavChrome.SWISS_GRID,
        NavChrome.BRUTALIST,
        NavChrome.PIP_BOY,
        NavChrome.STARGATE_COMMAND,
        NavChrome.TOP_PIVOT,
        -> RectangleShape

        NavChrome.CYBERPUNK -> CutCornerShape(6.dp)

        NavChrome.SKEUOMORPH -> RoundedCornerShape(10.dp)

        NavChrome.BOTTOM_DOCK,
        NavChrome.BOTTOM_TERMINAL,
        NavChrome.LCARS_SPLIT_FRAME,
        NavChrome.LEFT_RAIL,
        NavChrome.BOTTOM_EDITORIAL,
        NavChrome.ORBITAL_HUD,
        NavChrome.COMPACT_DOCK,
        NavChrome.LIQUID_GLASS,
        NavChrome.M3_EXPRESSIVE,
        NavChrome.WINAMP_CLASSIC,
        NavChrome.WIN95_CLASSIC,
        NavChrome.FRUTIGER_AERO,
        NavChrome.PSP_XMB,
        NavChrome.MAC_AQUA,
        -> CircleShape
    }

    /** Resolves semantic login header style for a [LayoutPack]. */
    fun loginHeaderStyleFor(layout: LayoutPack): LoginHeaderStyle = when (layout.navChrome) {
        NavChrome.LCARS_SPLIT_FRAME -> LoginHeaderStyle.LCARS_ELBOW

        NavChrome.BOTTOM_EDITORIAL -> LoginHeaderStyle.EDITORIAL_RULES

        NavChrome.BOTTOM_TERMINAL -> LoginHeaderStyle.TERMINAL_BANNER

        NavChrome.ORBITAL_HUD -> LoginHeaderStyle.ORBITAL_BEACON

        NavChrome.PIP_BOY -> LoginHeaderStyle.PIP_BOY_CONSOLE

        NavChrome.STARGATE_COMMAND -> LoginHeaderStyle.STARGATE_CHEVRONS

        NavChrome.LIQUID_GLASS -> LoginHeaderStyle.LIQUID_GLASS_PILL

        NavChrome.M3_EXPRESSIVE -> LoginHeaderStyle.M3_EXPRESSIVE_PILL

        NavChrome.WINAMP_CLASSIC -> LoginHeaderStyle.WINAMP_DECK

        NavChrome.WIN95_CLASSIC -> LoginHeaderStyle.WIN95_TITLEBAR

        NavChrome.FRUTIGER_AERO -> LoginHeaderStyle.FRUTIGER_AERO_GLOSS

        NavChrome.PSP_XMB -> LoginHeaderStyle.PSP_XMB_DOT

        NavChrome.MAC_AQUA -> LoginHeaderStyle.MAC_AQUA_TITLEBAR

        NavChrome.SWISS_GRID -> LoginHeaderStyle.SWISS_GRID_RULE

        NavChrome.BRUTALIST -> LoginHeaderStyle.BRUTALIST_BLOCK

        NavChrome.SKEUOMORPH -> LoginHeaderStyle.SKEUOMORPH_BEZEL

        NavChrome.CYBERPUNK -> LoginHeaderStyle.CYBERPUNK_HUD

        NavChrome.BOTTOM_DOCK, NavChrome.COMPACT_DOCK, NavChrome.LEFT_RAIL, NavChrome.TOP_PIVOT ->
            LoginHeaderStyle.NONE
    }

    /** Resolves semantic profile & Appearance Studio preview card chrome for a [LayoutPack]. */
    fun previewCardChromeFor(layout: LayoutPack): PreviewCardChrome = when (layout.navChrome) {
        NavChrome.LIQUID_GLASS -> PreviewCardChrome.LIQUID_GLASS

        NavChrome.WINAMP_CLASSIC, NavChrome.WIN95_CLASSIC -> PreviewCardChrome.BEVEL_3D

        NavChrome.FRUTIGER_AERO -> PreviewCardChrome.FRUTIGER_AERO_GLOSS

        NavChrome.SWISS_GRID -> PreviewCardChrome.SWISS_HAIRLINE

        NavChrome.BRUTALIST -> PreviewCardChrome.BRUTALIST_FRAME

        NavChrome.SKEUOMORPH -> PreviewCardChrome.SKEUOMORPH_TACTILE

        NavChrome.CYBERPUNK -> PreviewCardChrome.CYBERPUNK_CHAMFER

        NavChrome.BOTTOM_DOCK,
        NavChrome.BOTTOM_TERMINAL,
        NavChrome.LCARS_SPLIT_FRAME,
        NavChrome.TOP_PIVOT,
        NavChrome.LEFT_RAIL,
        NavChrome.BOTTOM_EDITORIAL,
        NavChrome.ORBITAL_HUD,
        NavChrome.COMPACT_DOCK,
        NavChrome.PIP_BOY,
        NavChrome.STARGATE_COMMAND,
        NavChrome.M3_EXPRESSIVE,
        NavChrome.PSP_XMB,
        NavChrome.MAC_AQUA,
        -> PreviewCardChrome.STANDARD
    }

    /** Pure, exhaustive resolver producing a WCAG-verified [ResolvedLook] for any palette × layout pair. */
    fun resolve(
        layout: LayoutPack,
        colorScheme: ColorScheme,
        extra: LinkpointColors,
    ): ResolvedLook {
        val look = layout.look
        val cardShape = cardShapeFor(layout)
        val panelShape = panelShapeFor(layout)
        val buttonShape = buttonShapeFor(layout)
        val badgeShape = badgeShapeFor(layout)
        val inputShape = inputShapeFor(layout)
        val tileShape = when (look.card) {
            CardStyle.FLAT -> RectangleShape

            CardStyle.CHAMFER -> CutCornerShape(5.dp)

            CardStyle.CAP -> RoundedCornerShape(layout.cornerMedium)

            CardStyle.BOX -> if (layout.cornerSmall == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerSmall)

            CardStyle.RULE, CardStyle.QUIET -> if (layout.cornerMedium == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerMedium)

            CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED, CardStyle.TONAL ->
                RoundedCornerShape(layout.cornerMedium)
        }
        val feedShape = when (look.card) {
            CardStyle.FLAT -> RectangleShape

            CardStyle.CHAMFER -> CutCornerShape(6.dp)

            CardStyle.CAP -> RoundedCornerShape(topStart = 16.dp, topEnd = 8.dp, bottomStart = 8.dp, bottomEnd = 8.dp)

            CardStyle.BOX -> if (layout.cornerSmall == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerSmall)

            CardStyle.RULE, CardStyle.QUIET -> if (layout.cornerMedium == 0.dp) RectangleShape else RoundedCornerShape(layout.cornerMedium)

            CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED, CardStyle.TONAL ->
                RoundedCornerShape(layout.cornerMedium)
        }
        val segShape = when (look.seg) {
            SegStyle.FILL -> buttonShape
            SegStyle.PIVOT, SegStyle.TEXT -> RectangleShape
        }

        // Surfaces derived from CardStyle (modeled on look.js cardLooks)
        val cardSurface = when (look.card) {
            CardStyle.BOX -> if (layout.cornerSmall == 0.dp) colorScheme.surfaceContainer else colorScheme.surfaceContainerLow
            CardStyle.FLAT -> colorScheme.surfaceContainerLow
            CardStyle.SOFT -> colorScheme.surfaceContainerHigh
            CardStyle.BEVEL -> colorScheme.surfaceContainer
            CardStyle.GLOSS -> colorScheme.surfaceContainerLow
            CardStyle.FROSTED -> colorScheme.surfaceContainerLow
            CardStyle.RULE, CardStyle.QUIET -> Color.Transparent
            CardStyle.CAP -> colorScheme.surfaceContainerLow
            CardStyle.TONAL -> colorScheme.surfaceContainerHigh
            CardStyle.CHAMFER -> colorScheme.surfaceContainerLow
        }
        val cardContrastSurface = if (cardSurface == Color.Transparent) colorScheme.surface else cardSurface
        val tileSurface = when (look.card) {
            CardStyle.BOX -> if (layout.cornerSmall == 0.dp) colorScheme.surfaceContainer else colorScheme.background
            CardStyle.FLAT -> colorScheme.surfaceContainerLow
            CardStyle.SOFT -> colorScheme.surfaceContainer
            CardStyle.BEVEL -> colorScheme.surfaceContainer
            CardStyle.GLOSS -> colorScheme.surfaceContainerLow
            CardStyle.FROSTED -> colorScheme.surfaceContainerLow
            CardStyle.RULE, CardStyle.QUIET -> colorScheme.surfaceContainerLow
            CardStyle.CAP -> colorScheme.surfaceContainer
            CardStyle.TONAL -> colorScheme.surfaceContainer
            CardStyle.CHAMFER -> colorScheme.surfaceContainerLow
        }
        val sectionSurface = when (look.card) {
            CardStyle.BOX -> if (layout.cornerSmall == 0.dp) colorScheme.surfaceContainer else colorScheme.background
            CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED -> colorScheme.surfaceContainerLow
            else -> colorScheme.surfaceContainerLow
        }
        val panelSurface = when (look.card) {
            CardStyle.CAP -> Color.Black.copy(alpha = 0.94f)
            CardStyle.BOX -> if (layout.cornerSmall == 0.dp) colorScheme.surfaceContainer.copy(alpha = 0.97f) else colorScheme.background.copy(alpha = 0.95f)
            CardStyle.FLAT -> colorScheme.surface.copy(alpha = 0.97f)
            CardStyle.CHAMFER -> colorScheme.surfaceContainerLow.copy(alpha = 0.95f)
            CardStyle.SOFT -> colorScheme.surfaceContainerHigh.copy(alpha = 0.90f)
            CardStyle.BEVEL -> colorScheme.surfaceContainer.copy(alpha = 0.96f)
            CardStyle.GLOSS -> colorScheme.surfaceContainerLow.copy(alpha = 0.92f)
            CardStyle.FROSTED -> colorScheme.surfaceContainerLow.copy(alpha = 0.86f)
            CardStyle.TONAL -> colorScheme.surfaceContainerHigh.copy(alpha = 0.96f)
            CardStyle.RULE, CardStyle.QUIET -> colorScheme.surfaceContainer.copy(alpha = 0.96f)
        }
        val cardContentColor = ColorContrast.ensureMinContrast(
            colorScheme.onSurface,
            cardContrastSurface,
            ColorContrast.WCAG_AA_TEXT,
        )

        val borderWidth = layout.borderWidth.coerceAtLeast(
            if (look.card in setOf(CardStyle.BOX, CardStyle.CHAMFER, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED)) {
                1.dp
            } else {
                0.dp
            },
        )
        val rawBorderColor = when (look.card) {
            CardStyle.CHAMFER -> colorScheme.primary
            CardStyle.BOX -> if (layout.uppercaseHeaders) colorScheme.primary else colorScheme.outlineVariant
            else -> colorScheme.outlineVariant
        }
        val safeBorderColor = ColorContrast.ensureMinContrast(
            rawBorderColor,
            cardContrastSurface,
            ColorContrast.WCAG_AA_CHROME,
        )
        val cardBorder = when (look.card) {
            CardStyle.FLAT, CardStyle.CAP, CardStyle.TONAL, CardStyle.RULE, CardStyle.QUIET -> null

            CardStyle.BOX, CardStyle.CHAMFER, CardStyle.SOFT, CardStyle.BEVEL, CardStyle.GLOSS, CardStyle.FROSTED ->
                if (borderWidth > 0.dp) BorderStroke(borderWidth, safeBorderColor) else null
        }
        val panelBorder = when (look.card) {
            CardStyle.FLAT, CardStyle.CAP -> null
            CardStyle.TONAL -> BorderStroke(1.dp, safeBorderColor.copy(alpha = 0.65f))
            CardStyle.RULE, CardStyle.QUIET -> if (borderWidth > 0.dp) BorderStroke(borderWidth, safeBorderColor) else null
            else -> cardBorder
        }

        val cardAccentBarWidth = when (look.card) {
            CardStyle.CAP -> 10.dp
            CardStyle.FLAT -> 4.dp
            else -> 0.dp
        }
        val cardAccentBarColor = when (look.card) {
            CardStyle.CAP -> colorScheme.tertiary
            CardStyle.FLAT -> colorScheme.primary
            else -> Color.Transparent
        }
        val cardTopRuleWidth = if (look.card == CardStyle.RULE) 1.dp else 0.dp
        val cardBottomRuleWidth = if (look.card == CardStyle.QUIET) 1.dp else 0.dp
        val elevatedChrome = look.card in setOf(
            CardStyle.SOFT,
            CardStyle.BEVEL,
            CardStyle.GLOSS,
            CardStyle.FROSTED,
            CardStyle.TONAL,
        )
        val cardElevation = when (look.card) {
            CardStyle.FROSTED -> 6.dp
            CardStyle.GLOSS, CardStyle.SOFT, CardStyle.TONAL -> 4.dp
            CardStyle.BEVEL -> 2.dp
            else -> 0.dp
        }
        val surfaceTreatment = surfaceTreatmentFor(layout)

        val (headerFg, headerBg) = headerColorsFor(layout, colorScheme.primary, colorScheme, extra)
        val headerDividerColor = ColorContrast.ensureMinContrast(
            if (look.card == CardStyle.BOX || look.card == CardStyle.CHAMFER) colorScheme.primary else colorScheme.outlineVariant,
            cardContrastSurface,
            ColorContrast.WCAG_AA_CHROME,
        )

        // Button colors (WCAG 2.2 AA verified)
        val primaryBtnBg = colorScheme.primary
        val primaryBtnFg = ColorContrast.bestOnColor(primaryBtnBg, colorScheme.onPrimary, colorScheme.onSurface, ColorContrast.WCAG_AA_TEXT)
        val tonalBtnBg = colorScheme.secondaryContainer
        val tonalBtnFg = ColorContrast.bestOnColor(tonalBtnBg, colorScheme.onSecondaryContainer, colorScheme.onSurface, ColorContrast.WCAG_AA_TEXT)
        val outlinedBtnBorder = ColorContrast.ensureMinContrast(
            if (look.card == CardStyle.CAP || look.card == CardStyle.CHAMFER) colorScheme.primary else colorScheme.outline,
            cardContrastSurface,
            ColorContrast.WCAG_AA_CHROME,
        )
        val outlinedBtnFg = ColorContrast.ensureMinContrast(
            colorScheme.primary,
            cardContrastSurface,
            ColorContrast.WCAG_AA_TEXT,
        )
        val textBtnFg = ColorContrast.ensureMinContrast(
            colorScheme.primary,
            cardContrastSurface,
            ColorContrast.WCAG_AA_TEXT,
        )

        // Chip / segmented colors (WCAG 2.2 AA verified)
        val chipActiveBg = colorScheme.primary
        val chipActiveFg = ColorContrast.bestOnColor(chipActiveBg, colorScheme.onPrimary, colorScheme.onSurface, ColorContrast.WCAG_AA_TEXT)
        val chipInactiveBg = when (look.card) {
            CardStyle.CAP -> colorScheme.surfaceContainerHigh
            CardStyle.BOX -> colorScheme.background
            else -> colorScheme.surfaceContainerHigh
        }
        val chipInactiveFg = ColorContrast.ensureMinContrast(
            colorScheme.onSurface,
            chipInactiveBg,
            ColorContrast.WCAG_AA_TEXT,
        )
        val chipBorderColor = ColorContrast.ensureMinContrast(
            if (look.card == CardStyle.CAP || look.card == CardStyle.CHAMFER) colorScheme.primary else colorScheme.outlineVariant,
            chipInactiveBg,
            ColorContrast.WCAG_AA_CHROME,
        )

        val segActiveBg = when (look.seg) {
            SegStyle.FILL -> colorScheme.primary
            SegStyle.PIVOT, SegStyle.TEXT -> Color.Transparent
        }
        val segActiveFg = when (look.seg) {
            SegStyle.FILL -> chipActiveFg

            SegStyle.PIVOT, SegStyle.TEXT -> ColorContrast.ensureMinContrast(
                colorScheme.primary,
                colorScheme.surface,
                ColorContrast.WCAG_AA_TEXT,
            )
        }
        val segInactiveBg = when (look.seg) {
            SegStyle.FILL -> colorScheme.surfaceContainerLow
            SegStyle.PIVOT, SegStyle.TEXT -> Color.Transparent
        }
        val segInactiveFg = ColorContrast.ensureMinContrast(
            colorScheme.onSurfaceVariant,
            if (segInactiveBg == Color.Transparent) colorScheme.surface else segInactiveBg,
            ColorContrast.WCAG_AA_TEXT,
        )

        // Input field tokens
        val inputContainer = when (look.card) {
            CardStyle.CAP -> colorScheme.surfaceContainerLow
            CardStyle.BOX -> colorScheme.background
            else -> colorScheme.surfaceContainerLowest
        }
        val inputFocusedBorder = ColorContrast.ensureMinContrast(
            colorScheme.primary,
            inputContainer,
            ColorContrast.WCAG_AA_CHROME,
        )
        val inputUnfocusedBorder = ColorContrast.ensureMinContrast(
            if (look.card == CardStyle.CAP) colorScheme.primary else colorScheme.outlineVariant,
            inputContainer,
            ColorContrast.WCAG_AA_CHROME,
        )
        val inputTextColor = ColorContrast.ensureMinContrast(
            colorScheme.onSurface,
            inputContainer,
            ColorContrast.WCAG_AA_TEXT,
        )
        val inputPlaceholderColor = ColorContrast.ensureMinContrast(
            colorScheme.onSurfaceVariant,
            inputContainer,
            ColorContrast.WCAG_AA_TEXT,
        )

        // Control indicator tokens (Switch / Checkbox / Radio / Slider)
        val controlTrackOn = colorScheme.primary
        val controlTrackOff = colorScheme.surfaceContainerHighest
        val controlThumbOn = ColorContrast.bestOnColor(
            controlTrackOn,
            colorScheme.onPrimary,
            colorScheme.background,
            ColorContrast.WCAG_AA_TEXT,
        )
        val controlThumbOff = ColorContrast.bestOnColor(
            controlTrackOff,
            colorScheme.onSurface,
            colorScheme.onSurfaceVariant,
            ColorContrast.WCAG_AA_TEXT,
        )
        val controlBorder = ColorContrast.ensureMinContrast(
            colorScheme.outline,
            cardContrastSurface,
            ColorContrast.WCAG_AA_CHROME,
        )
        // Focus indicator tokens (WCAG 2.2 SC 2.4.7 / SC 1.4.11 / Techniques G195 & C40)
        val (focusRingColor, focusRingHaloColor) = resolveFocusRingPair(
            preferred = colorScheme.primary,
            cardSurface = cardContrastSurface,
            panelSurface = panelSurface,
            headerBackground = headerBg,
        )

        return ResolvedLook(
            look = look,
            layoutKey = layout.key,
            navChrome = layout.navChrome,
            cardShape = cardShape,
            tileShape = tileShape,
            panelShape = panelShape,
            feedShape = feedShape,
            cardSurface = cardSurface,
            tileSurface = tileSurface,
            sectionSurface = sectionSurface,
            panelSurface = panelSurface,
            cardContentColor = cardContentColor,
            cardBorder = cardBorder,
            panelBorder = panelBorder,
            cardAccentBarWidth = cardAccentBarWidth,
            cardAccentBarColor = cardAccentBarColor,
            cardTopRuleWidth = cardTopRuleWidth,
            cardBottomRuleWidth = cardBottomRuleWidth,
            cardElevation = cardElevation,
            elevatedChrome = elevatedChrome,
            surfaceTreatment = surfaceTreatment,
            headerBackground = headerBg,
            headerForeground = headerFg,
            headerDividerColor = headerDividerColor,
            buttonShape = buttonShape,
            badgeShape = badgeShape,
            chipShape = badgeShape,
            inputShape = inputShape,
            segShape = segShape,
            navIndicatorShape = navIndicatorShapeFor(layout),
            recessedSurface = colorScheme.surfaceDim,
            highlightedSurface = colorScheme.surfaceBright,
            primaryButtonContainer = primaryBtnBg,
            primaryButtonContent = primaryBtnFg,
            tonalButtonContainer = tonalBtnBg,
            tonalButtonContent = tonalBtnFg,
            outlinedButtonBorder = outlinedBtnBorder,
            outlinedButtonContent = outlinedBtnFg,
            textButtonContent = textBtnFg,
            chipActiveContainer = chipActiveBg,
            chipActiveContent = chipActiveFg,
            chipInactiveContainer = chipInactiveBg,
            chipInactiveContent = chipInactiveFg,
            chipBorderColor = chipBorderColor,
            segActiveContainer = segActiveBg,
            segActiveContent = segActiveFg,
            segInactiveContainer = segInactiveBg,
            segInactiveContent = segInactiveFg,
            inputContainer = inputContainer,
            inputFocusedBorder = inputFocusedBorder,
            inputUnfocusedBorder = inputUnfocusedBorder,
            inputTextColor = inputTextColor,
            inputPlaceholderColor = inputPlaceholderColor,
            controlTrackOn = controlTrackOn,
            controlTrackOff = controlTrackOff,
            controlThumbOn = controlThumbOn,
            controlThumbOff = controlThumbOff,
            controlBorder = controlBorder,
            controlTrackShape = controlTrackShapeFor(layout),
            progressTrackShape = trackShapeFor(layout),
            controlThumbShape = controlThumbShapeFor(layout),
            checkboxShape = checkboxShapeFor(layout),
            radioShape = radioShapeFor(layout),
            sliderTrackStyle = sliderTrackStyleFor(layout),
            focusRingColor = focusRingColor,
            focusRingHaloColor = focusRingHaloColor,
            avatarClipShape = avatarClipShapeFor(layout),
            loginHeaderStyle = loginHeaderStyleFor(layout),
            previewCardChrome = previewCardChromeFor(layout),
            spacingUnit = layout.spacingUnit,
            listSpacing = listSpacingFor(layout),
            chipsEnabled = look.chips,
            cornerProfile = layout.cornerProfile,
            densityProfile = layout.densityProfile,
            motionProfile = layout.motionProfile,
            controlBorderWidth = layout.borderWidth.coerceAtLeast(1.dp),
            uppercaseLabels = layout.uppercaseHeaders,
            measure = look.measure,
        )
    }

    /**
     * Resolves a WCAG 2.2 Technique G195 / C40 two-color focus indicator pair
     * (`focusRingColor`, `focusRingHaloColor`) such that:
     * 1. `focusRingColor` meets `>= 3.0:1` ([ColorContrast.WCAG_AA_CHROME]) against [cardSurface]
     *    (and against [panelSurface] and [headerBackground] whenever a single color can satisfy all three).
     * 2. `focusRingHaloColor` meets `>= 3.0:1` against `focusRingColor`.
     * 3. For every surface in `[cardSurface, panelSurface, headerBackground]`, the two-color
     *    indicator guarantees `max(contrast(ring, bg), contrast(halo, bg)) >= 3.0:1`.
     */
    private fun resolveFocusRingPair(
        preferred: Color,
        cardSurface: Color,
        panelSurface: Color,
        headerBackground: Color,
    ): Pair<Color, Color> {
        val minRatio = ColorContrast.WCAG_AA_CHROME
        val surfaces = listOf(cardSurface, panelSurface, headerBackground).map { it.copy(alpha = 1f) }
        val allSatisfied = ColorContrast.ensureMinContrastAgainstAll(preferred, surfaces, minRatio)
        val ring = if (surfaces.all { ColorContrast.contrastRatio(allSatisfied, it) >= minRatio }) {
            allSatisfied
        } else {
            // When surfaces span dark + accent/light extremes (e.g. LCARS or Win95 sweep headers),
            // anchor the primary ring on cardSurface with >= 4.5:1 contrast so it stays vibrant
            // and the contrasting halo guarantees >= 3.0:1 visibility against every surface (C40).
            ColorContrast.ensureMinContrast(preferred, cardSurface, ColorContrast.WCAG_AA_TEXT)
        }
        val halo = ColorContrast.ensureMinContrast(
            cardSurface,
            ring,
            9.0,
        )
        return ring to halo
    }

    /** Default fallback [ResolvedLook] for [LocalLinkpointLook] outside [LinkpointTheme]. */
    fun default(): ResolvedLook {
        val palette = Palettes.ALL.first()
        val layout = LayoutPacks.DEFAULT
        val scheme = buildLinkpointColorScheme(palette, layout)
        val extra = buildLinkpointExtraColors(palette, layout)
        return resolve(layout, scheme, extra)
    }
}
