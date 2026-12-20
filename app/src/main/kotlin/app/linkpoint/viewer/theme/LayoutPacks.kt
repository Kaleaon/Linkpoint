package app.linkpoint.viewer.theme

import androidx.annotation.StringRes
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.viewer.R

/**
 * Structural navigation chrome for each of Linkpoint's orthogonal layout packs
 * (docs/NEW-VERSION-DESIGN.md §7: Geometry ⊥ colour).
 */
enum class NavChrome {
    /** Floating rounded glass/pill bottom dock (swaps to side rail on wide screens). */
    BOTTOM_DOCK,

    /** 1dp wireframe monospace terminal command bar (swaps to wireframe rail on wide screens). */
    BOTTOM_TERMINAL,

    /** Authentic LCARS split-frame elbow spine on a pure-black void. */
    LCARS_SPLIT_FRAME,

    /** Bold oversized flat header + horizontally scrollable Metro top pivot bar. */
    TOP_PIVOT,

    /** Persistent architectural left rail with crisp hairline vertical/horizontal rules. */
    LEFT_RAIL,

    /** Serif masthead top bar with editorial rules + ruled bottom index strip. */
    BOTTOM_EDITORIAL,

    /** Floating translucent canopy + glowing capsule dock tailored for 3D cockpit immersion. */
    ORBITAL_HUD,

    /** Ultra-slim spatial dock/rail with compact spacing to maximize 3D viewport space. */
    COMPACT_DOCK,

    /** Retro-futuristic Pip-Boy CRT wrist console with notched top tabs, monospace telemetry, and optional scanlines. */
    PIP_BOY,

    /** Stargate Command chevron console with 7-chevron telemetry strip and angular tactical framing. */
    STARGATE_COMMAND,

    /** Translucent floating Liquid Glass capsule dock with AGSL refractive shaders and frosted panels. */
    LIQUID_GLASS,

    /** Bold Material Design 3 Expressive geometry with high-contrast pill indicators and expressive typography. */
    M3_EXPRESSIVE,

    /** Classic Winamp beveled gunmetal player with sunken LED readout, live spectrum EQ, and transport dock. */
    WINAMP_CLASSIC,

    /** Authentic Windows 95/98 chiseled 3D beveled desktop chrome with titlebars and bottom Start taskbar. */
    WIN95_CLASSIC,

    /** Late-2000s Frutiger Aero glossy wet-glass panels, 48% specular horizon reflection, and glowing orb taskbar. */
    FRUTIGER_AERO,

    /** PlayStation PSP XMB minimalist cross-media bar floating over animated undulating silk wave ribbons. */
    PSP_XMB,

    /** Classic Mac OS X Aqua brushed pinstripe chrome, left traffic-light gel controls, and floating glass dock. */
    MAC_AQUA,

    /** International Typographic Style strict column grid on a left rail with hairline rules and 0dp corners. */
    SWISS_GRID,

    /** Raw web brutalism with hard 1dp sharp boxes, 0dp corners, and exposed monospace headers. */
    BRUTALIST,

    /** Pre-flat tactile mobile chrome with soft rounded panels and filled segmented controls. */
    SKEUOMORPH,

    /** High-tech cyberpunk HUD with chamfered cuts, wireframe borders, and left telemetry rail. */
    CYBERPUNK,
}

/** True when this layout pack utilizes frosted backdrop blur, refractive AGSL shaders, or animated glass atmosphere. */
fun NavChrome.supportsGlassEffects(): Boolean = this in setOf(
    NavChrome.LIQUID_GLASS,
    NavChrome.FRUTIGER_AERO,
    NavChrome.MAC_AQUA,
    NavChrome.ORBITAL_HUD,
    NavChrome.BOTTOM_DOCK,
    NavChrome.PSP_XMB,
)

/**
 * Semantic header layout style from linkpoint-design `layouts.js`.
 */
enum class HeadStyle {
    STACK,
    SWEEP,
    PIVOT,
    RULE,
    EDITORIAL,
    TITLEBAR,
}

/**
 * Semantic card & panel treatment from linkpoint-design `layouts.js` / `look.js`.
 */
enum class CardStyle {
    BOX,
    CRT,
    FLAT,
    SOFT,
    BEVEL,
    GLOSS,
    FROSTED,
    RULE,
    QUIET,
    CAP,
    TONAL,
    CHAMFER,
}

/**
 * Semantic segmented control / tab strip treatment from linkpoint-design `layouts.js` / `look.js`.
 */
enum class SegStyle {
    FILL,
    PIVOT,
    TEXT,
}

/**
 * Composable semantic look tokens attached to every [LayoutPack], matching `layouts.js`.
 * Drives card chrome, headers, segmented controls, chips, spacing, and reading measure
 * without duplicating per-screen `when (navChrome)` switches.
 */
@Immutable
data class LayoutLook(
    val head: HeadStyle,
    val card: CardStyle,
    val seg: SegStyle,
    val chips: Boolean,
    val gap: Dp,
    val measure: Dp? = null,
)

/**
 * Corner geometry profile from linkpoint-design `layout-schema.v3.json`.
 */
enum class CornerProfile(val label: String, @param:StringRes val labelRes: Int) {
    SHARP("Sharp", labelRes = R.string.enum_corner_profile_sharp),
    ROUNDED("Rounded", labelRes = R.string.enum_corner_profile_rounded),
    PILLED("Pilled", labelRes = R.string.enum_corner_profile_pilled),
}

/**
 * Spacing density tier from linkpoint-design `layout-schema.v3.json`.
 */
enum class DensityProfile(val label: String, @param:StringRes val labelRes: Int) {
    COMPACT("Compact", labelRes = R.string.enum_density_profile_compact),
    STANDARD("Standard", labelRes = R.string.enum_density_profile_standard),
    COMFORTABLE("Comfortable", labelRes = R.string.enum_density_profile_comfortable),
}

/**
 * Motion curve profile from linkpoint-design `android-canonical-tokens.schema.v4.json`.
 */
enum class MotionProfile(val label: String, @param:StringRes val labelRes: Int) {
    REDUCED("Reduced", labelRes = R.string.enum_motion_profile_reduced),
    STANDARD("Standard", labelRes = R.string.enum_motion_profile_standard),
    EXPRESSIVE("Expressive", labelRes = R.string.enum_motion_profile_expressive),
}

/**
 * Explicit four-corner navigation indicator radius contract from linkpoint-design schema v4
 * (`navIndicatorRadiusDp`), preserving asymmetric indicators such as LCARS (`0, 999, 999, 0`).
 */
@Immutable
data class NavIndicatorRadius(
    val topStart: Dp,
    val topEnd: Dp,
    val bottomEnd: Dp,
    val bottomStart: Dp,
) {
    constructor(all: Dp) : this(
        topStart = all,
        topEnd = all,
        bottomEnd = all,
        bottomStart = all,
    )

    val isZero: Boolean
        get() = topStart == 0.dp && topEnd == 0.dp && bottomEnd == 0.dp && bottomStart == 0.dp
}

/**
 * Floater and panel shadow policy from linkpoint-design `layout-schema.v3.json`.
 */
enum class ShadowPolicy(val label: String, @param:StringRes val labelRes: Int) {
    NONE("None", labelRes = R.string.enum_shadow_policy_none),
    BEVEL("Bevel", labelRes = R.string.enum_shadow_policy_bevel),
    ELEVATED("Elevated", labelRes = R.string.enum_shadow_policy_elevated),
}

/**
 * Immutable structural geometry & typography contract for a layout pack.
 * Every layout pack pairs orthogonally with every Ktheme palette.
 */
@Immutable
data class LayoutPack(
    val key: String,
    val name: String,
    val subtitle: String,
    val navChrome: NavChrome,
    val cornerSmall: Dp,
    val cornerMedium: Dp,
    val cornerLarge: Dp,
    val navIndicatorRadius: NavIndicatorRadius = NavIndicatorRadius(cornerSmall),
    val borderWidth: Dp,
    val useVoidBackground: Boolean,
    val uppercaseHeaders: Boolean,
    val displayFontFamily: FontFamily,
    val bodyFontFamily: FontFamily,
    val spacingUnit: Dp,
    val headerLetterSpacing: Float,
    val cornerProfile: CornerProfile = CornerProfile.ROUNDED,
    val densityProfile: DensityProfile = DensityProfile.STANDARD,
    val motionProfile: MotionProfile = MotionProfile.STANDARD,
    val shadowPolicy: ShadowPolicy = ShadowPolicy.ELEVATED,
    val look: LayoutLook,
) {
    /** True when this layout pack defines a strictly sharp 0dp corner profile (e.g. Metro, Windows 95). */
    val isSharpCorners: Boolean
        get() = cornerSmall == 0.dp && cornerMedium == 0.dp && cornerLarge == 0.dp

    /** Bottom-anchored or inspector sheet shape; emits cut corners on chamfer packs and collapses to 0dp on sharp packs. */
    fun topSheetShape(): CornerBasedShape = when {
        look.card == CardStyle.CHAMFER -> CutCornerShape(
            topStart = cornerLarge.coerceAtLeast(8.dp),
            topEnd = cornerLarge.coerceAtLeast(8.dp),
            bottomStart = cornerSmall.coerceAtLeast(4.dp),
            bottomEnd = cornerSmall.coerceAtLeast(4.dp),
        )

        isSharpCorners -> RoundedCornerShape(0.dp)

        else -> RoundedCornerShape(
            topStart = cornerLarge,
            topEnd = cornerLarge,
            bottomStart = cornerSmall,
            bottomEnd = cornerSmall,
        )
    }

    /** End-aligned slide-over drawer with rounded or chamfered start edge; collapses to 0dp on sharp packs. */
    fun startDockedDrawerShape(): CornerBasedShape = when {
        look.card == CardStyle.CHAMFER -> CutCornerShape(
            topStart = cornerMedium.coerceAtLeast(6.dp),
            topEnd = 0.dp,
            bottomStart = cornerMedium.coerceAtLeast(6.dp),
            bottomEnd = 0.dp,
        )

        isSharpCorners -> RoundedCornerShape(0.dp)

        else -> RoundedCornerShape(
            topStart = cornerMedium,
            topEnd = 0.dp,
            bottomStart = cornerMedium,
            bottomEnd = 0.dp,
        )
    }

    /** Sheet drag handle shape: chamfered bar on chamfer packs, flat square bar on sharp 0dp packs, capsule pill otherwise. */
    fun dragHandleShape(): CornerBasedShape = when {
        look.card == CardStyle.CHAMFER -> CutCornerShape(2.dp)
        isSharpCorners -> RoundedCornerShape(0.dp)
        else -> RoundedCornerShape(999.dp)
    }
}

object LayoutPacks {
    // Build-time generated canonical layout packs from linkpoint-design (21)
    val POLISHED: LayoutPack = CanonicalLayoutPacks.POLISHED
    val ORBITAL: LayoutPack = CanonicalLayoutPacks.ORBITAL
    val COMPACT: LayoutPack = CanonicalLayoutPacks.COMPACT
    val STARGATE: LayoutPack = CanonicalLayoutPacks.STARGATE
    val WINAMP: LayoutPack = CanonicalLayoutPacks.WINAMP
    val PSP_XMB: LayoutPack = CanonicalLayoutPacks.PSP_XMB
    val MAC_AQUA: LayoutPack = CanonicalLayoutPacks.MAC_AQUA
    val TERMINAL: LayoutPack = CanonicalLayoutPacks.TERMINAL
    val PIP_BOY: LayoutPack = CanonicalLayoutPacks.PIP_BOY
    val SWISS: LayoutPack = CanonicalLayoutPacks.SWISS
    val BRUTALIST: LayoutPack = CanonicalLayoutPacks.BRUTALIST
    val SKEUOMORPH: LayoutPack = CanonicalLayoutPacks.SKEUOMORPH
    val LCARS: LayoutPack = CanonicalLayoutPacks.LCARS
    val METRO: LayoutPack = CanonicalLayoutPacks.METRO
    val FRUTIGER_AERO: LayoutPack = CanonicalLayoutPacks.FRUTIGER_AERO
    val RULE_RAIL: LayoutPack = CanonicalLayoutPacks.RULE_RAIL
    val PRESS: LayoutPack = CanonicalLayoutPacks.PRESS
    val LIQUID_GLASS: LayoutPack = CanonicalLayoutPacks.LIQUID_GLASS
    val M3_EXPRESSIVE: LayoutPack = CanonicalLayoutPacks.M3_EXPRESSIVE
    val CYBERPUNK: LayoutPack = CanonicalLayoutPacks.CYBERPUNK
    val WIN95: LayoutPack = CanonicalLayoutPacks.WIN95
    val RETRO_OS: LayoutPack = CanonicalLayoutPacks.WIN95

    /** All 21 canonical layout packs from linkpoint-design. */
    val ALL: List<LayoutPack> = CanonicalLayoutPacks.ALL
    val DEFAULT: LayoutPack = POLISHED

    /** Canonical layout keys sourced from linkpoint-design. */
    val CANONICAL_KEYS: Set<String> = CanonicalLayoutPacks.CANONICAL_KEYS

    /** Canonical key aliases (e.g. `art_deco` -> `rule_rail`, `modern_glass` -> `liquid_glass`, `material3` -> `m3_expressive`). */
    val ALIASES: Map<String, String> = CanonicalLayoutPacks.ALIASES

    private val byKeyMap: Map<String, LayoutPack> = ALL.associateBy { it.key }

    fun isCanonical(key: String?): Boolean {
        val resolved = resolveKey(key) ?: return false
        return resolved in CANONICAL_KEYS
    }

    /** Resolves a layout key or canonical alias to a registered Android layout key, or null if unknown. */
    fun resolveKey(key: String?): String? {
        val raw = key?.trim()?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val mapped = ALIASES[raw] ?: raw
        return mapped.takeIf { byKeyMap.containsKey(it) }
    }

    /** Curated signature combinations from linkpoint-design and classic app skins for one-tap selection. */
    val FEATURED_COMBOS: List<FeaturedDesignCombo> = listOf(
        FeaturedDesignCombo("cyberpunk_vaporwave", "Cyberpunk", CYBERPUNK.key, "vaporwave"),
        FeaturedDesignCombo("liquid_glass_light", "Liquid Glass", LIQUID_GLASS.key, "liquid_glass"),
        FeaturedDesignCombo("pipboy_3000", "Pip-Boy 3000", PIP_BOY.key, "pipboy_green"),
        FeaturedDesignCombo("mojave_amber", "Mojave Amber", PIP_BOY.key, "pipboy_amber"),
        FeaturedDesignCombo("metro_zune_hd", "Zune Metro", METRO.key, "metro_zune"),
        FeaturedDesignCombo("winamp_classic_combo", "Winamp 2.x", WINAMP.key, "winamp_classic"),
        FeaturedDesignCombo("win95_desktop", "Windows 95", WIN95.key, "win95_classic"),
        FeaturedDesignCombo("frutiger_aero_glass", "Frutiger Aero", FRUTIGER_AERO.key, "aero_aurora"),
        FeaturedDesignCombo("psp_xmb_wave", "PSP XMB", PSP_XMB.key, "xmb_wave"),
        FeaturedDesignCombo("mac_aqua_gel", "Mac OS Aqua", MAC_AQUA.key, "aqua_pinstripe"),
        FeaturedDesignCombo("stargate_atlantis", "Stargate Atlantis", STARGATE.key, "stargate_atlantis"),
        FeaturedDesignCombo("m3_expressive_dark", "M3 Expressive", M3_EXPRESSIVE.key, "material_design_dark"),
        FeaturedDesignCombo("lcars_tng", "LCARS TNG", LCARS.key, "lcars_tng"),
    )

    fun byKey(key: String?): LayoutPack {
        val resolved = resolveKey(key)
        return (if (resolved != null) byKeyMap[resolved] else null) ?: DEFAULT
    }

    fun shapesFor(pack: LayoutPack): Shapes = if (pack.look.card == CardStyle.CHAMFER) {
        val small = pack.cornerSmall.coerceAtLeast(4.dp)
        val medium = pack.cornerMedium.coerceAtLeast(6.dp)
        val large = pack.cornerLarge.coerceAtLeast(8.dp)
        Shapes(
            extraSmall = CutCornerShape(small),
            small = CutCornerShape(small),
            medium = CutCornerShape(medium),
            large = CutCornerShape(large),
            extraLarge = CutCornerShape(large),
        )
    } else {
        Shapes(
            extraSmall = RoundedCornerShape(pack.cornerSmall),
            small = RoundedCornerShape(pack.cornerSmall),
            medium = RoundedCornerShape(pack.cornerMedium),
            large = RoundedCornerShape(pack.cornerLarge),
            extraLarge = RoundedCornerShape(pack.cornerLarge),
        )
    }

    fun typographyFor(pack: LayoutPack, largeTypeEnabled: Boolean = false): Typography {
        val base = Typography()
        val df = pack.displayFontFamily
        val bf = pack.bodyFontFamily
        val tracking = pack.headerLetterSpacing.sp
        val headlineWeight = when (pack.navChrome) {
            NavChrome.TOP_PIVOT, NavChrome.PSP_XMB -> FontWeight.Light

            NavChrome.LCARS_SPLIT_FRAME,
            NavChrome.BOTTOM_TERMINAL,
            NavChrome.ORBITAL_HUD,
            NavChrome.PIP_BOY,
            NavChrome.STARGATE_COMMAND,
            NavChrome.M3_EXPRESSIVE,
            NavChrome.WINAMP_CLASSIC,
            NavChrome.WIN95_CLASSIC,
            NavChrome.BRUTALIST,
            NavChrome.CYBERPUNK,
            -> FontWeight.Bold

            NavChrome.BOTTOM_EDITORIAL,
            NavChrome.LIQUID_GLASS,
            NavChrome.FRUTIGER_AERO,
            NavChrome.MAC_AQUA,
            NavChrome.SWISS_GRID,
            NavChrome.SKEUOMORPH,
            -> FontWeight.SemiBold

            else -> FontWeight.SemiBold
        }
        if (!largeTypeEnabled) {
            return Typography(
                displayLarge = base.displayLarge.copy(fontFamily = df, fontWeight = headlineWeight),
                displayMedium = base.displayMedium.copy(fontFamily = df, fontWeight = headlineWeight),
                displaySmall = base.displaySmall.copy(fontFamily = df, fontWeight = headlineWeight),
                headlineLarge = base.headlineLarge.copy(fontFamily = df, fontWeight = headlineWeight, letterSpacing = tracking),
                headlineMedium = base.headlineMedium.copy(fontFamily = df, fontWeight = headlineWeight, letterSpacing = tracking),
                headlineSmall = base.headlineSmall.copy(fontFamily = df, fontWeight = headlineWeight, letterSpacing = tracking),
                titleLarge = base.titleLarge.copy(fontFamily = df, fontWeight = FontWeight.SemiBold, letterSpacing = tracking),
                titleMedium = base.titleMedium.copy(fontFamily = df, fontWeight = FontWeight.SemiBold, letterSpacing = tracking),
                titleSmall = base.titleSmall.copy(fontFamily = df, fontWeight = FontWeight.SemiBold, letterSpacing = tracking),
                bodyLarge = base.bodyLarge.copy(fontFamily = bf),
                bodyMedium = base.bodyMedium.copy(fontFamily = bf),
                bodySmall = base.bodySmall.copy(fontFamily = bf),
                labelLarge = base.labelLarge.copy(fontFamily = df, fontWeight = FontWeight.SemiBold),
                labelMedium = base.labelMedium.copy(fontFamily = bf, fontWeight = FontWeight.Medium),
                labelSmall = base.labelSmall.copy(fontFamily = bf),
            )
        }
        return Typography(
            displayLarge = base.displayLarge.copy(fontFamily = df, fontWeight = headlineWeight, fontSize = 36.sp, lineHeight = 48.sp),
            displayMedium = base.displayMedium.copy(fontFamily = df, fontWeight = headlineWeight, fontSize = 34.sp, lineHeight = 46.sp),
            displaySmall = base.displaySmall.copy(fontFamily = df, fontWeight = headlineWeight, fontSize = 32.sp, lineHeight = 44.sp),
            headlineLarge = base.headlineLarge.copy(
                fontFamily = df,
                fontWeight = headlineWeight,
                letterSpacing = tracking,
                fontSize = 32.sp,
                lineHeight = 44.sp,
            ),
            headlineMedium = base.headlineMedium.copy(
                fontFamily = df,
                fontWeight = headlineWeight,
                letterSpacing = tracking,
                fontSize = 28.sp,
                lineHeight = 40.sp,
            ),
            headlineSmall = base.headlineSmall.copy(
                fontFamily = df,
                fontWeight = headlineWeight,
                letterSpacing = tracking,
                fontSize = 26.sp,
                lineHeight = 36.sp,
            ),
            titleLarge = base.titleLarge.copy(
                fontFamily = df,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = tracking,
                fontSize = 22.sp,
                lineHeight = 32.sp,
            ),
            titleMedium = base.titleMedium.copy(
                fontFamily = df,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = tracking,
                fontSize = 20.sp,
                lineHeight = 28.sp,
            ),
            titleSmall = base.titleSmall.copy(
                fontFamily = df,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = tracking,
                fontSize = 18.sp,
                lineHeight = 26.sp,
            ),
            bodyLarge = base.bodyLarge.copy(fontFamily = bf, fontSize = 18.sp, lineHeight = 29.sp),
            bodyMedium = base.bodyMedium.copy(fontFamily = bf, fontSize = 18.sp, lineHeight = 29.sp),
            bodySmall = base.bodySmall.copy(fontFamily = bf, fontSize = 16.sp, lineHeight = 26.sp),
            labelLarge = base.labelLarge.copy(fontFamily = df, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 24.sp),
            labelMedium = base.labelMedium.copy(fontFamily = bf, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 22.sp),
            labelSmall = base.labelSmall.copy(fontFamily = bf, fontSize = 14.sp, lineHeight = 22.sp),
        )
    }
}

/** Palette families per docs/NEW-VERSION-DESIGN.md §7. */
enum class PaletteFamily(val label: String, @param:StringRes val labelRes: Int) {
    ALL("All", labelRes = R.string.enum_palette_family_all),
    TERMINAL_NEON("Terminal & Neon", labelRes = R.string.enum_palette_family_terminal_neon),
    CONSOLE_AMBER("Console & Amber", labelRes = R.string.enum_palette_family_console_amber),
    METAL_JEWEL("Metal & Jewel", labelRes = R.string.enum_palette_family_metal_jewel),
    DAYLIGHT("Daylight", labelRes = R.string.enum_palette_family_daylight),
}

/** Curated layout × palette pairing featured in Appearance Studio. */
@Immutable
data class FeaturedDesignCombo(
    val id: String,
    val label: String,
    val layoutKey: String,
    val paletteKey: String,
)

/**
 * Palette families per docs/NEW-VERSION-DESIGN.md §7, following the design
 * repo's explicit FAMILIES table (palettes.js) for all 64 canonical palettes.
 */
fun PaletteDef.family(): PaletteFamily = CanonicalPalettes.FAMILIES[key]
    ?: if (light) PaletteFamily.DAYLIGHT else PaletteFamily.METAL_JEWEL
