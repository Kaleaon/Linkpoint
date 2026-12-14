package app.linkpoint.viewer.theme

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * Hand-maintained Android-only layout packs that extend [CanonicalLayoutPacks]
 * with mobile-native and classic desktop/console skins.
 */
object AndroidExtensionLayoutPacks {
    val POLISHED = LayoutPack(
        key = "polished",
        name = "Polished / Glass",
        subtitle = "Rounded glass dock, soft surfaces, airy spacing",
        navChrome = NavChrome.BOTTOM_DOCK,
        cornerSmall = 10.dp,
        cornerMedium = 16.dp,
        cornerLarge = 22.dp,
        borderWidth = 1.dp,
        useVoidBackground = false,
        uppercaseHeaders = false,
        displayFontFamily = FontFamily.SansSerif,
        bodyFontFamily = FontFamily.SansSerif,
        spacingUnit = 12.dp,
        headerLetterSpacing = 0.25f,
        look = LayoutLook(
            head = HeadStyle.STACK,
            card = CardStyle.SOFT,
            seg = SegStyle.FILL,
            chips = true,
            gap = 12.dp,
        ),
    )

    val ORBITAL = LayoutPack(
        key = "orbital",
        name = "Orbital HUD",
        subtitle = "Floating translucent canopy, capsule chips, wide 3D viewport",
        navChrome = NavChrome.ORBITAL_HUD,
        cornerSmall = 14.dp,
        cornerMedium = 20.dp,
        cornerLarge = 26.dp,
        borderWidth = 1.dp,
        useVoidBackground = false,
        uppercaseHeaders = true,
        displayFontFamily = FontFamily.SansSerif,
        bodyFontFamily = FontFamily.SansSerif,
        spacingUnit = 10.dp,
        headerLetterSpacing = 1.0f,
        look = LayoutLook(
            head = HeadStyle.STACK,
            card = CardStyle.SOFT,
            seg = SegStyle.FILL,
            chips = true,
            gap = 10.dp,
        ),
    )

    val COMPACT = LayoutPack(
        key = "compact",
        name = "Compact Dock",
        subtitle = "Ultra-slim spatial dock & rail, tight chrome, max world area",
        navChrome = NavChrome.COMPACT_DOCK,
        cornerSmall = 6.dp,
        cornerMedium = 10.dp,
        cornerLarge = 14.dp,
        borderWidth = 0.75.dp,
        useVoidBackground = false,
        uppercaseHeaders = false,
        displayFontFamily = FontFamily.SansSerif,
        bodyFontFamily = FontFamily.SansSerif,
        spacingUnit = 8.dp,
        headerLetterSpacing = 0.2f,
        look = LayoutLook(
            head = HeadStyle.STACK,
            card = CardStyle.BOX,
            seg = SegStyle.FILL,
            chips = true,
            gap = 8.dp,
        ),
    )

    val STARGATE = LayoutPack(
        key = "stargate",
        name = "Stargate Command",
        subtitle = "7-chevron telemetry strip, angular frames & tactical dock",
        navChrome = NavChrome.STARGATE_COMMAND,
        cornerSmall = 4.dp,
        cornerMedium = 6.dp,
        cornerLarge = 10.dp,
        borderWidth = 1.25.dp,
        useVoidBackground = false,
        uppercaseHeaders = true,
        displayFontFamily = FontFamily.SansSerif,
        bodyFontFamily = FontFamily.SansSerif,
        spacingUnit = 10.dp,
        headerLetterSpacing = 1.4f,
        look = LayoutLook(
            head = HeadStyle.SWEEP,
            card = CardStyle.CHAMFER,
            seg = SegStyle.FILL,
            chips = true,
            gap = 8.dp,
        ),
    )

    val WINAMP = LayoutPack(
        key = "winamp",
        name = "Winamp Classic",
        subtitle = "3D beveled gunmetal chassis, LED spectrum EQ & transport dock",
        navChrome = NavChrome.WINAMP_CLASSIC,
        cornerSmall = 0.dp,
        cornerMedium = 1.dp,
        cornerLarge = 2.dp,
        borderWidth = 1.5.dp,
        useVoidBackground = false,
        uppercaseHeaders = true,
        displayFontFamily = FontFamily.Monospace,
        bodyFontFamily = FontFamily.Monospace,
        spacingUnit = 8.dp,
        headerLetterSpacing = 1.1f,
        look = LayoutLook(
            head = HeadStyle.STACK,
            card = CardStyle.BOX,
            seg = SegStyle.FILL,
            chips = true,
            gap = 8.dp,
        ),
    )

    val PSP_XMB = LayoutPack(
        key = "psp_xmb",
        name = "PSP XMB",
        subtitle = "Cross-Media icon bar floating over animated silk wave ribbons",
        navChrome = NavChrome.PSP_XMB,
        cornerSmall = 8.dp,
        cornerMedium = 12.dp,
        cornerLarge = 16.dp,
        borderWidth = 0.75.dp,
        useVoidBackground = false,
        uppercaseHeaders = false,
        displayFontFamily = FontFamily.SansSerif,
        bodyFontFamily = FontFamily.SansSerif,
        spacingUnit = 10.dp,
        headerLetterSpacing = 0.45f,
        look = LayoutLook(
            head = HeadStyle.PIVOT,
            card = CardStyle.SOFT,
            seg = SegStyle.TEXT,
            chips = false,
            gap = 10.dp,
        ),
    )

    val MAC_AQUA = LayoutPack(
        key = "mac_aqua",
        name = "Mac OS Aqua",
        subtitle = "Brushed pinstripe chrome, traffic-light gels & floating glass dock",
        navChrome = NavChrome.MAC_AQUA,
        cornerSmall = 8.dp,
        cornerMedium = 12.dp,
        cornerLarge = 16.dp,
        borderWidth = 1.dp,
        useVoidBackground = false,
        uppercaseHeaders = false,
        displayFontFamily = FontFamily.SansSerif,
        bodyFontFamily = FontFamily.SansSerif,
        spacingUnit = 10.dp,
        headerLetterSpacing = 0.15f,
        look = LayoutLook(
            head = HeadStyle.STACK,
            card = CardStyle.SOFT,
            seg = SegStyle.FILL,
            chips = true,
            gap = 10.dp,
        ),
    )

    val ALL: List<LayoutPack> = listOf(
        POLISHED,
        ORBITAL,
        COMPACT,
        STARGATE,
        WINAMP,
        PSP_XMB,
        MAC_AQUA,
    )
}
