// Pure-Kotlin layout-pack descriptor catalog and geometry derivation.
// Zero Compose or Android framework imports so layout model and switcher
// unit tests execute on plain JVM while staying aligned with linkpoint-design
// layout-variations.json and LayoutPacks.ALL (all 21 registered Android packs).
package app.linkpoint.viewer.layout

/** Structural navigation model from linkpoint-design `layout-variations.json`. */
enum class LpNavModel {
    RAIL,
    SWEEP,
    TILES,
    TABS,
}

/** Spacing density profile from linkpoint-design `layout-variations.json`. */
enum class LpDensityProfile {
    COMPACT,
    STANDARD,
    COMFORTABLE,
}

/**
 * Pure-Kotlin structural descriptor for a layout pack.
 *
 * Fields mirror `LayoutPacks.ALL` and `linkpoint-design` metadata (`navModel`,
 * `densityProfile`, `spacingUnitDp`, `gapDp`, `navChromeName`) without
 * importing Compose `Dp` or `NavChrome`.
 */
data class LpLayoutPackDescriptor(
    val key: String,
    val navChromeName: String,
    val navModel: LpNavModel,
    val densityProfile: LpDensityProfile,
    val spacingUnitDp: Int,
    val gapDp: Int,
)

/**
 * Optional per-pack geometry overrides for packs with fixed standards contracts
 * (e.g. LCARS 76 dp elbow rail / 4 dp gap, Terminal 12 dp metadata floor) or
 * pinned O1/O5 bridge baselines.
 */
data class LpGeometryOverride(
    val dockRailWidthDp: Int? = null,
    val dockBarHeightDp: Int? = null,
    val chatBarHeightDp: Int? = null,
    val toolbarHeightDp: Int? = null,
    val minimapSizeDp: Int? = null,
    val panelGapDp: Int? = null,
    val floatingDefaultWidthDp: Int? = null,
    val floatingDefaultHeightDp: Int? = null,
    val sideDockMinWidthDp: Int? = null,
    val sideDockMaxWidthDp: Int? = null,
    val zenHidesChrome: Boolean? = null,
    val minMetadataDp: Int? = null,
)

/**
 * Canonical pure-Kotlin descriptor table for all 21 Android layout packs
 * (14 generated canonical packs + 7 Android extension packs) and their
 * canonical key aliases.
 */
object LpLayoutPackDescriptors {

    private const val DEFAULT_FLOATING_WIDTH_DP = 480
    private const val DEFAULT_FLOATING_HEIGHT_DP = 360
    private const val DEFAULT_SIDE_DOCK_MIN_WIDTH_DP = 240
    private const val DEFAULT_SIDE_DOCK_MAX_WIDTH_DP = 480

    /** All 21 layout pack descriptors aligned with `LayoutPacks.ALL`. */
    val ALL: List<LpLayoutPackDescriptor> = listOf(
        // 6 original bridge packs
        LpLayoutPackDescriptor(
            key = "polished",
            navChromeName = "BOTTOM_DOCK",
            navModel = LpNavModel.TABS,
            densityProfile = LpDensityProfile.COMFORTABLE,
            spacingUnitDp = 14,
            gapDp = 12,
        ),
        LpLayoutPackDescriptor(
            key = "terminal",
            navChromeName = "BOTTOM_TERMINAL",
            navModel = LpNavModel.TABS,
            densityProfile = LpDensityProfile.STANDARD,
            spacingUnitDp = 12,
            gapDp = 9,
        ),
        LpLayoutPackDescriptor(
            key = "lcars",
            navChromeName = "LCARS_SPLIT_FRAME",
            navModel = LpNavModel.SWEEP,
            densityProfile = LpDensityProfile.COMPACT,
            spacingUnitDp = 10,
            gapDp = 6,
        ),
        LpLayoutPackDescriptor(
            key = "metro",
            navChromeName = "TOP_PIVOT",
            navModel = LpNavModel.TILES,
            densityProfile = LpDensityProfile.COMPACT,
            spacingUnitDp = 14,
            gapDp = 2,
        ),
        LpLayoutPackDescriptor(
            key = "rule_rail",
            navChromeName = "LEFT_RAIL",
            navModel = LpNavModel.RAIL,
            densityProfile = LpDensityProfile.COMPACT,
            spacingUnitDp = 11,
            gapDp = 0,
        ),
        LpLayoutPackDescriptor(
            key = "press",
            navChromeName = "BOTTOM_EDITORIAL",
            navModel = LpNavModel.TABS,
            densityProfile = LpDensityProfile.COMPACT,
            spacingUnitDp = 14,
            gapDp = 0,
        ),
        // Remaining 15 packs (9 canonical + 6 Android extension)
        LpLayoutPackDescriptor(
            key = "orbital",
            navChromeName = "ORBITAL_HUD",
            navModel = LpNavModel.TABS,
            densityProfile = LpDensityProfile.STANDARD,
            spacingUnitDp = 12,
            gapDp = 10,
        ),
        LpLayoutPackDescriptor(
            key = "compact",
            navChromeName = "COMPACT_DOCK",
            navModel = LpNavModel.RAIL,
            densityProfile = LpDensityProfile.COMPACT,
            spacingUnitDp = 10,
            gapDp = 8,
        ),
        LpLayoutPackDescriptor(
            key = "pipboy",
            navChromeName = "PIP_BOY",
            navModel = LpNavModel.TABS,
            densityProfile = LpDensityProfile.STANDARD,
            spacingUnitDp = 12,
            gapDp = 10,
        ),
        LpLayoutPackDescriptor(
            key = "stargate",
            navChromeName = "STARGATE_COMMAND",
            navModel = LpNavModel.SWEEP,
            densityProfile = LpDensityProfile.COMPACT,
            spacingUnitDp = 10,
            gapDp = 8,
        ),
        LpLayoutPackDescriptor(
            key = "liquid_glass",
            navChromeName = "LIQUID_GLASS",
            navModel = LpNavModel.TABS,
            densityProfile = LpDensityProfile.COMFORTABLE,
            spacingUnitDp = 14,
            gapDp = 12,
        ),
        LpLayoutPackDescriptor(
            key = "m3_expressive",
            navChromeName = "M3_EXPRESSIVE",
            navModel = LpNavModel.TABS,
            densityProfile = LpDensityProfile.COMFORTABLE,
            spacingUnitDp = 14,
            gapDp = 10,
        ),
        LpLayoutPackDescriptor(
            key = "winamp",
            navChromeName = "WINAMP_CLASSIC",
            navModel = LpNavModel.TABS,
            densityProfile = LpDensityProfile.COMPACT,
            spacingUnitDp = 8,
            gapDp = 8,
        ),
        LpLayoutPackDescriptor(
            key = "win95",
            navChromeName = "WIN95_CLASSIC",
            navModel = LpNavModel.TABS,
            densityProfile = LpDensityProfile.STANDARD,
            spacingUnitDp = 12,
            gapDp = 8,
        ),
        LpLayoutPackDescriptor(
            key = "frutiger_aero",
            navChromeName = "FRUTIGER_AERO",
            navModel = LpNavModel.TABS,
            densityProfile = LpDensityProfile.COMFORTABLE,
            spacingUnitDp = 14,
            gapDp = 11,
        ),
        LpLayoutPackDescriptor(
            key = "psp_xmb",
            navChromeName = "PSP_XMB",
            navModel = LpNavModel.TILES,
            densityProfile = LpDensityProfile.STANDARD,
            spacingUnitDp = 12,
            gapDp = 10,
        ),
        LpLayoutPackDescriptor(
            key = "mac_aqua",
            navChromeName = "MAC_AQUA",
            navModel = LpNavModel.TABS,
            densityProfile = LpDensityProfile.STANDARD,
            spacingUnitDp = 12,
            gapDp = 10,
        ),
        LpLayoutPackDescriptor(
            key = "swiss",
            navChromeName = "SWISS_GRID",
            navModel = LpNavModel.RAIL,
            densityProfile = LpDensityProfile.COMFORTABLE,
            spacingUnitDp = 16,
            gapDp = 16,
        ),
        LpLayoutPackDescriptor(
            key = "brutalist",
            navChromeName = "BRUTALIST",
            navModel = LpNavModel.TABS,
            densityProfile = LpDensityProfile.COMPACT,
            spacingUnitDp = 8,
            gapDp = 4,
        ),
        LpLayoutPackDescriptor(
            key = "skeuomorph",
            navChromeName = "SKEUOMORPH",
            navModel = LpNavModel.TABS,
            densityProfile = LpDensityProfile.STANDARD,
            spacingUnitDp = 12,
            gapDp = 8,
        ),
        LpLayoutPackDescriptor(
            key = "cyberpunk",
            navChromeName = "CYBERPUNK",
            navModel = LpNavModel.RAIL,
            densityProfile = LpDensityProfile.COMPACT,
            spacingUnitDp = 10,
            gapDp = 4,
        ),
    )

    val BY_KEY: Map<String, LpLayoutPackDescriptor> = ALL.associateBy { it.key }

    /**
     * Canonical layout key aliases sourced from `CanonicalLayoutPacks.ALIASES`
     * (generated from `canonical-tokens.json`).
     */
    val ALIASES: Map<String, String> = mapOf(
        "art_deco" to "rule_rail",
        "modern_glass" to "liquid_glass",
        "material3" to "m3_expressive",
        "retro_os" to "win95",
        "sweep" to "lcars",
        "tiles" to "metro",
        "glass" to "frutiger_aero",
        "rules" to "rule_rail",
        "retro-os" to "win95",
        "frutiger-aero" to "frutiger_aero",
        "art-deco" to "rule_rail",
        "modern-glass" to "liquid_glass",
        "windows-phone-metro" to "metro",
        "ink-terminal-modern" to "terminal",
        "psp-xmb" to "psp_xmb",
        "mac-aqua" to "mac_aqua",
    )

    /**
     * Explicit overrides preserving exact O1/O5 bridge baselines and fixed
     * standards contracts (`lcars` rail 76 / gap 4, `terminal` minMetadataDp 12).
     */
    val PACK_OVERRIDES: Map<String, LpGeometryOverride> = mapOf(
        "polished" to LpGeometryOverride(
            dockRailWidthDp = 320,
            dockBarHeightDp = 56,
            chatBarHeightDp = 120,
            toolbarHeightDp = 56,
            minimapSizeDp = 192,
            panelGapDp = 8,
        ),
        "terminal" to LpGeometryOverride(
            dockRailWidthDp = 300,
            dockBarHeightDp = 48,
            chatBarHeightDp = 140,
            toolbarHeightDp = 48,
            minimapSizeDp = 192,
            panelGapDp = 8,
            minMetadataDp = 12,
        ),
        "lcars" to LpGeometryOverride(
            dockRailWidthDp = 76,
            dockBarHeightDp = 48,
            chatBarHeightDp = 120,
            toolbarHeightDp = 48,
            minimapSizeDp = 192,
            panelGapDp = 4,
        ),
        "metro" to LpGeometryOverride(
            dockRailWidthDp = 320,
            dockBarHeightDp = 64,
            chatBarHeightDp = 120,
            toolbarHeightDp = 64,
            minimapSizeDp = 192,
            panelGapDp = 8,
        ),
        "rule_rail" to LpGeometryOverride(
            dockRailWidthDp = 280,
            dockBarHeightDp = 56,
            chatBarHeightDp = 110,
            toolbarHeightDp = 56,
            minimapSizeDp = 192,
            panelGapDp = 6,
        ),
        "press" to LpGeometryOverride(
            dockRailWidthDp = 300,
            dockBarHeightDp = 56,
            chatBarHeightDp = 110,
            toolbarHeightDp = 56,
            minimapSizeDp = 192,
            panelGapDp = 8,
        ),
    )

    /**
     * Derives an [LpPackGeometry] record from a pack's navigation model, density
     * profile, spacing unit, and gap, then applies any explicit pack override.
     */
    fun deriveGeometry(descriptor: LpLayoutPackDescriptor): LpPackGeometry {
        val derivedRailWidthDp = when (descriptor.navModel) {
            LpNavModel.RAIL -> when (descriptor.densityProfile) {
                LpDensityProfile.COMPACT -> 264 + (descriptor.spacingUnitDp - 8) * 2
                LpDensityProfile.STANDARD -> 280 + (descriptor.spacingUnitDp - 10) * 2
                LpDensityProfile.COMFORTABLE -> 296 + (descriptor.spacingUnitDp - 12) * 2
            }

            LpNavModel.SWEEP -> when (descriptor.densityProfile) {
                LpDensityProfile.COMPACT -> 260
                LpDensityProfile.STANDARD -> 280
                LpDensityProfile.COMFORTABLE -> 300
            }

            LpNavModel.TILES -> when (descriptor.densityProfile) {
                LpDensityProfile.COMPACT -> 300
                LpDensityProfile.STANDARD -> 312
                LpDensityProfile.COMFORTABLE -> 328
            }

            LpNavModel.TABS -> when (descriptor.densityProfile) {
                LpDensityProfile.COMPACT -> 272 + (descriptor.spacingUnitDp - 8) * 2
                LpDensityProfile.STANDARD -> 296 + (descriptor.spacingUnitDp - 10) * 2
                LpDensityProfile.COMFORTABLE -> 320 + (descriptor.spacingUnitDp - 12) * 2
            }
        }

        val derivedBarHeightDp = when (descriptor.navModel) {
            LpNavModel.TILES -> when (descriptor.densityProfile) {
                LpDensityProfile.COMPACT -> 56
                LpDensityProfile.STANDARD -> 60
                LpDensityProfile.COMFORTABLE -> 64
            }

            LpNavModel.RAIL, LpNavModel.SWEEP -> when (descriptor.densityProfile) {
                LpDensityProfile.COMPACT -> 48
                LpDensityProfile.STANDARD -> 52
                LpDensityProfile.COMFORTABLE -> 56
            }

            LpNavModel.TABS -> when (descriptor.densityProfile) {
                LpDensityProfile.COMPACT -> 48
                LpDensityProfile.STANDARD -> 52
                LpDensityProfile.COMFORTABLE -> 58
            }
        }.coerceAtLeast(LpLayoutModel.HEADER_STRIP_DP)

        val derivedChatBarHeightDp = when (descriptor.navModel) {
            LpNavModel.RAIL, LpNavModel.SWEEP -> when (descriptor.densityProfile) {
                LpDensityProfile.COMPACT -> 104
                LpDensityProfile.STANDARD -> 112
                LpDensityProfile.COMFORTABLE -> 120
            }

            LpNavModel.TABS, LpNavModel.TILES -> when (descriptor.densityProfile) {
                LpDensityProfile.COMPACT -> 108
                LpDensityProfile.STANDARD -> 116
                LpDensityProfile.COMFORTABLE -> 124
            }
        }

        val derivedMinimapSizeDp = when (descriptor.densityProfile) {
            LpDensityProfile.COMPACT -> 176
            LpDensityProfile.STANDARD -> 192
            LpDensityProfile.COMFORTABLE -> 200
        }

        val derivedPanelGapDp = descriptor.gapDp.coerceIn(4, 12)

        val override = PACK_OVERRIDES[descriptor.key]
        return LpPackGeometry(
            packKey = descriptor.key,
            dockRailWidthDp = override?.dockRailWidthDp ?: derivedRailWidthDp,
            dockBarHeightDp = (override?.dockBarHeightDp ?: derivedBarHeightDp)
                .coerceAtLeast(LpLayoutModel.HEADER_STRIP_DP),
            chatBarHeightDp = override?.chatBarHeightDp ?: derivedChatBarHeightDp,
            toolbarHeightDp = (override?.toolbarHeightDp ?: derivedBarHeightDp)
                .coerceAtLeast(LpLayoutModel.HEADER_STRIP_DP),
            minimapSizeDp = override?.minimapSizeDp ?: derivedMinimapSizeDp,
            panelGapDp = override?.panelGapDp ?: derivedPanelGapDp,
            floatingDefaultWidthDp = override?.floatingDefaultWidthDp ?: DEFAULT_FLOATING_WIDTH_DP,
            floatingDefaultHeightDp = override?.floatingDefaultHeightDp ?: DEFAULT_FLOATING_HEIGHT_DP,
            sideDockMinWidthDp = override?.sideDockMinWidthDp ?: DEFAULT_SIDE_DOCK_MIN_WIDTH_DP,
            sideDockMaxWidthDp = override?.sideDockMaxWidthDp ?: DEFAULT_SIDE_DOCK_MAX_WIDTH_DP,
            zenHidesChrome = override?.zenHidesChrome ?: true,
            minMetadataDp = override?.minMetadataDp ?: 0,
        )
    }

    /** Builds the complete 21-pack [LpLayoutModel.GEOMETRY] table. */
    fun buildGeometryMap(): Map<String, LpPackGeometry> = ALL.associate { descriptor ->
        descriptor.key to deriveGeometry(descriptor)
    }
}
