package app.linkpoint.viewer.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.ViewParent
import android.view.Window
import androidx.compose.foundation.LocalIndication
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled

/** The extra tokens a palette carries beyond Material's scheme. */
@Immutable
class LinkpointColors(
    val ok: Color,
    val warn: Color,
    val info: Color,
    val sky1: Color,
    val sky2: Color,
    val ground: Color,
    val ground2: Color,
    val badge: Color,
    val onBadge: Color,
    val onOk: Color = Color.Black,
    val onWarn: Color = Color.Black,
    val onInfo: Color = Color.Black,
    val isLight: Boolean = false,
    val overlayScrim: Color = Color.Black,
    val onOverlayScrim: Color = Color.White,
    val specularHighlight: Color = Color.White,
    val trackFill: Color = Color(0xFF0A0D10),
    val trackOutline: Color = Color(0xFF7A8B99),
    val hudScrim: Color = Color(0xFF0A0D10),
    val reticleHalo: Color = Color.Black,
    val mutedTabOnBackground: Color = Color(0xFF9EA8B3),
    val mutedOnSurface: Color = Color(0xFFB5BFC9),
)

val LocalLinkpoint = staticCompositionLocalOf {
    LinkpointColors(
        ok = Color.Green,
        warn = Color.Yellow,
        info = Color.Cyan,
        sky1 = Color.Blue,
        sky2 = Color.Blue,
        ground = Color.Gray,
        ground2 = Color.Black,
        badge = Color.Gray,
        onBadge = Color.Black,
    )
}

val LocalLinkpointLayout = staticCompositionLocalOf { LayoutPacks.DEFAULT }

/** Semantic resolved look tokens for the active palette × layout pack, memoized per pair. */
val LocalLinkpointLook = staticCompositionLocalOf { LookResolver.default() }

/** Resolved motion tokens for the active layout pack, power/hardware policy, and reduced-motion state. */
val LocalLinkpointMotion = staticCompositionLocalOf { MotionResolver.default() }

/** Whether the optional Pip-Boy CRT scanline & phosphor vignette overlay is active. */
val LocalCrtEffectsEnabled = staticCompositionLocalOf { true }

/** Whether Liquid Glass AGSL refractive shaders, frosted blur, and animated silk-wave effects are enabled. */
val LocalGlassEffectsEnabled = staticCompositionLocalOf { true }

/** Whether continuous decorative animations (silk wave, EQ visualizer, skeleton shimmer) are allowed by power/tier policy. */
val LocalDecorativeMotionAllowed = staticCompositionLocalOf { true }

/** Whether the in-app semantic Large Type typography scale is active. */
val LocalLargeTypeEnabled = staticCompositionLocalOf { false }

/** Minimum effective font scale floor applied to responsive layout guards when Large Type is active. */
const val LARGE_TYPE_FONT_SCALE_FLOOR: Float = 1.35f

/**
 * Returns the effective font scale for responsive layout guards (scrollable nav bars,
 * adaptive side rail widths, collapsed header actions), applying a [LARGE_TYPE_FONT_SCALE_FLOOR]
 * floor when [largeTypeEnabled] is active while preserving higher Android OS font scales.
 */
fun effectiveFontScale(fontScale: Float, largeTypeEnabled: Boolean): Float = if (largeTypeEnabled) {
    maxOf(fontScale, LARGE_TYPE_FONT_SCALE_FLOOR)
} else {
    fontScale
}

private fun PaletteDef.color(k: String) = Color(c.getValue(k))

private fun PaletteDef.optionalColor(k: String): Color? = c[k]?.let(::Color)

private fun resolveRawPrimary(
    palette: PaletteDef,
    forceVoid: Boolean,
    rawInk: Color,
): Color {
    val palettePri = palette.color("pri")
    if (!forceVoid || !palette.light) return palettePri
    val chroma = maxOf(palettePri.red, palettePri.green, palettePri.blue) -
        minOf(palettePri.red, palettePri.green, palettePri.blue)
    return if (chroma < 0.02f) rawInk else palettePri
}

/**
 * Pure, unit-testable Material 3 [ColorScheme] builder for any [PaletteDef] × [LayoutPack] pair.
 *
 * Maps every M3 tonal & semantic slot (preventing default M3 purple/gray bleed) and enforces
 * WCAG 2.1 contrast automatically via [ColorContrast] (design §7).
 */
fun buildLinkpointColorScheme(
    palette: PaletteDef,
    layout: LayoutPack = LayoutPacks.DEFAULT,
): ColorScheme {
    val forceVoid = layout.useVoidBackground
    val effectiveLight = palette.light && !forceVoid

    val rawBg = if (forceVoid) Color(0xFF000000) else palette.color("bg")
    val rawSurf = if (forceVoid) Color(0xFF0E0E14) else palette.color("surf")
    val rawSurf2 = if (forceVoid) {
        Color(0xFF1A1A24)
    } else {
        palette.surfaceContainerHigh?.let(::Color) ?: palette.color("surf2")
    }

    val rawInk = if (forceVoid && palette.light) Color(0xFFF4F6FA) else palette.color("ink")
    val rawInk2 = if (forceVoid && palette.light) Color(0xFFC2C9D6) else palette.color("ink2")

    val panelSurfaces = listOf(rawBg, rawSurf, rawSurf2)
    val panelChromeFloor = 3.15

    val baseInk = ColorContrast.ensureMinContrastAgainstAll(rawInk, panelSurfaces, ColorContrast.WCAG_AA_TEXT)
    val surfHighest = if (!forceVoid && palette.surfaceContainerHighest != null) {
        Color(palette.surfaceContainerHighest)
    } else if (effectiveLight) {
        ColorContrast.blend(rawSurf2, baseInk, 0.08f)
    } else {
        ColorContrast.blend(rawSurf2, baseInk, 0.10f)
    }
    val textSurfaces = listOf(rawBg, rawSurf, rawSurf2, surfHighest)

    val ink = ColorContrast.ensureMinContrastAgainstAll(rawInk, textSurfaces, ColorContrast.WCAG_AA_TEXT)
    val ink2 = ColorContrast.ensureMinContrastAgainstAll(rawInk2, textSurfaces, ColorContrast.WCAG_AA_TEXT)

    val pri = ColorContrast.ensureMinContrastAgainstAll(
        resolveRawPrimary(palette, forceVoid, rawInk),
        panelSurfaces,
        ColorContrast.WCAG_AA_TEXT,
    )
    val onPri = ColorContrast.bestOnColor(pri, palette.color("onpri"), ink, ColorContrast.WCAG_AA_TEXT)

    val rawPriC = if (forceVoid && palette.light) ColorContrast.blend(pri, rawBg, 0.72f) else palette.color("priC")
    val onPriC = ColorContrast.bestOnColor(rawPriC, palette.color("onpriC"), ink, ColorContrast.WCAG_AA_TEXT)

    val sec = ColorContrast.ensureMinContrastAgainstBoth(palette.color("sec"), rawBg, rawSurf, ColorContrast.WCAG_AA_TEXT)
    val onSec = ColorContrast.bestOnColor(sec, palette.color("onsec"), ink, ColorContrast.WCAG_AA_TEXT)

    val secContainer = if (effectiveLight) {
        ColorContrast.blend(sec, rawSurf, 0.76f)
    } else {
        ColorContrast.blend(sec, rawSurf2, 0.65f)
    }
    val onSecContainer = ColorContrast.bestOnColor(secContainer, ink, rawBg, ColorContrast.WCAG_AA_TEXT)

    val tert = ColorContrast.ensureMinContrastAgainstBoth(palette.color("sec2"), rawBg, rawSurf, ColorContrast.WCAG_AA_TEXT)
    val onTert = ColorContrast.bestOnColor(tert, rawBg, ink, ColorContrast.WCAG_AA_TEXT)

    val tertContainer = if (effectiveLight) {
        ColorContrast.blend(tert, rawSurf, 0.78f)
    } else {
        ColorContrast.blend(tert, rawSurf2, 0.68f)
    }
    val onTertContainer = ColorContrast.bestOnColor(tertContainer, ink, rawBg, ColorContrast.WCAG_AA_TEXT)

    val err = ColorContrast.ensureMinContrastAgainstAll(palette.color("err"), panelSurfaces, ColorContrast.WCAG_AA_TEXT)
    val preferredOnErr = palette.optionalColor("onerr") ?: if (effectiveLight) Color.White else rawBg
    val onErr = ColorContrast.bestOnColor(err, preferredOnErr, ink, ColorContrast.WCAG_AA_TEXT)
    val errContainer = if (effectiveLight) {
        ColorContrast.blend(err, Color.White, 0.84f)
    } else {
        ColorContrast.blend(err, rawBg, 0.72f)
    }
    val onErrContainer = ColorContrast.bestOnColor(errContainer, ink, err, ColorContrast.WCAG_AA_TEXT)

    val rawOutv = if (forceVoid) {
        ColorContrast.blend(pri, rawSurf2, 0.55f)
    } else {
        palette.color("outv")
    }
    val outv = ColorContrast.ensureMinContrastAgainstAll(rawOutv, panelSurfaces, panelChromeFloor)

    val surfLowest = if (!forceVoid && palette.surfaceContainerLowest != null) {
        Color(palette.surfaceContainerLowest)
    } else if (effectiveLight) {
        Color.White
    } else {
        rawBg
    }
    val surfLow = if (!forceVoid && palette.surfaceContainerLow != null) {
        Color(palette.surfaceContainerLow)
    } else {
        ColorContrast.blend(rawBg, rawSurf, 0.55f)
    }
    val surfDefault = if (!forceVoid && palette.surfaceContainer != null) {
        Color(palette.surfaceContainer)
    } else {
        rawSurf
    }
    val surfHigh = if (!forceVoid && palette.surfaceContainerHigh != null) {
        Color(palette.surfaceContainerHigh)
    } else {
        rawSurf2
    }
    // Decoupled from surfaceContainerHigh (rawSurf2) so recessed track/chip surfaces
    // never collapse to 1.00:1 against elevated panels.
    val surfVariant = if (effectiveLight) {
        ColorContrast.blend(rawSurf, Color.White, 0.45f)
    } else {
        ColorContrast.blend(rawBg, rawSurf, 0.45f)
    }
    val surfDim = if (!forceVoid && palette.surfaceDim != null) {
        Color(palette.surfaceDim)
    } else if (effectiveLight) {
        ColorContrast.blend(rawBg, ink, 0.06f)
    } else {
        rawBg
    }
    val surfBright = if (!forceVoid && palette.surfaceBright != null) {
        Color(palette.surfaceBright)
    } else if (effectiveLight) {
        Color.White
    } else {
        surfHighest
    }

    val inverseSurface = ink
    val inverseOnSurface = ColorContrast.bestOnColor(inverseSurface, rawBg, rawSurf, ColorContrast.WCAG_AA_TEXT)
    val inversePrimary = ColorContrast.ensureMinContrast(pri, inverseSurface, ColorContrast.WCAG_AA_CHROME)

    val base = if (effectiveLight) lightColorScheme() else darkColorScheme()
    return base.copy(
        primary = pri,
        onPrimary = onPri,
        primaryContainer = rawPriC,
        onPrimaryContainer = onPriC,
        inversePrimary = inversePrimary,
        secondary = sec,
        onSecondary = onSec,
        secondaryContainer = secContainer,
        onSecondaryContainer = onSecContainer,
        tertiary = tert,
        onTertiary = onTert,
        tertiaryContainer = tertContainer,
        onTertiaryContainer = onTertContainer,
        background = rawBg,
        onBackground = ink,
        surface = rawSurf,
        onSurface = ink,
        surfaceVariant = surfVariant,
        onSurfaceVariant = ink2,
        surfaceTint = pri,
        inverseSurface = inverseSurface,
        inverseOnSurface = inverseOnSurface,
        error = err,
        onError = onErr,
        errorContainer = errContainer,
        onErrorContainer = onErrContainer,
        outline = ink2,
        outlineVariant = outv,
        scrim = Color.Black,
        surfaceBright = surfBright,
        surfaceDim = surfDim,
        surfaceContainerLowest = surfLowest,
        surfaceContainerLow = surfLow,
        surfaceContainer = surfDefault,
        surfaceContainerHigh = surfHigh,
        surfaceContainerHighest = surfHighest,
    )
}

/**
 * Pure, unit-testable extra Linkpoint semantic tokens builder with automatic WCAG contrast.
 */
fun buildLinkpointExtraColors(
    palette: PaletteDef,
    layout: LayoutPack = LayoutPacks.DEFAULT,
): LinkpointColors {
    val forceVoid = layout.useVoidBackground
    val effectiveLight = palette.light && !forceVoid
    val bg = if (forceVoid) Color(0xFF000000) else palette.color("bg")
    val surf = if (forceVoid) Color(0xFF0E0E14) else palette.color("surf")
    // The elevated panel container (== the scheme's surfaceContainerHigh): status tokens
    // are drawn as text and accents on tool-panel containers, not only on bg/surf, so they
    // must hold chrome contrast against this third surface too.
    val surf2 = if (forceVoid) {
        Color(0xFF1A1A24)
    } else {
        palette.surfaceContainerHigh?.let(::Color) ?: palette.color("surf2")
    }
    val panelSurfaces = listOf(bg, surf, surf2)
    val rawInk = if (forceVoid && palette.light) Color(0xFFF4F6FA) else palette.color("ink")
    val rawInk2 = if (forceVoid && palette.light) Color(0xFFC2C9D6) else palette.color("ink2")
    val baseInk = ColorContrast.ensureMinContrastAgainstAll(rawInk, panelSurfaces, ColorContrast.WCAG_AA_TEXT)
    val surfLowest = if (!forceVoid && palette.surfaceContainerLowest != null) {
        Color(palette.surfaceContainerLowest)
    } else if (effectiveLight) {
        Color.White
    } else {
        bg
    }
    val surfLow = if (!forceVoid && palette.surfaceContainerLow != null) {
        Color(palette.surfaceContainerLow)
    } else {
        ColorContrast.blend(bg, surf, 0.55f)
    }
    val surfHighest = if (!forceVoid && palette.surfaceContainerHighest != null) {
        Color(palette.surfaceContainerHighest)
    } else if (effectiveLight) {
        ColorContrast.blend(surf2, baseInk, 0.08f)
    } else {
        ColorContrast.blend(surf2, baseInk, 0.10f)
    }
    val textSurfaces = listOf(bg, surf, surf2, surfHighest)
    val ink = ColorContrast.ensureMinContrastAgainstAll(rawInk, textSurfaces, ColorContrast.WCAG_AA_TEXT)
    val ink2 = ColorContrast.ensureMinContrastAgainstAll(rawInk2, textSurfaces, ColorContrast.WCAG_AA_TEXT)

    fun statusToken(raw: Color, minRatio: Double): Color = ColorContrast.ensureMinContrastAgainstAll(raw, panelSurfaces, minRatio)

    val ok = statusToken(palette.color("ok"), ColorContrast.WCAG_AA_TEXT)
    val warn = statusToken(palette.color("warn"), ColorContrast.WCAG_AA_TEXT)
    val info = statusToken(palette.color("info"), ColorContrast.WCAG_AA_TEXT)
    val badge = statusToken(palette.color("bdg"), ColorContrast.WCAG_AA_CHROME)
    val onBadge = ColorContrast.bestOnColor(badge, palette.color("onbdg"), ink, ColorContrast.WCAG_AA_TEXT)
    val onOk = ColorContrast.bestOnColor(ok, palette.optionalColor("onok") ?: bg, ink, ColorContrast.WCAG_AA_TEXT)
    val onWarn = ColorContrast.bestOnColor(warn, palette.optionalColor("onwarn") ?: bg, ink, ColorContrast.WCAG_AA_TEXT)
    val onInfo = ColorContrast.bestOnColor(info, bg, ink, ColorContrast.WCAG_AA_TEXT)
    val overlayScrim = if (effectiveLight) {
        ColorContrast.blend(surf, Color.White, 0.35f)
    } else {
        ColorContrast.blend(bg, Color.Black, 0.55f)
    }
    val onOverlayScrim = ColorContrast.bestOnColor(
        overlayScrim,
        ink,
        if (effectiveLight) Color.Black else Color.White,
        ColorContrast.WCAG_AA_TEXT,
    )
    val specularHighlight = if (effectiveLight) {
        ColorContrast.blend(Color.White, ink, 0.18f)
    } else {
        ColorContrast.blend(ink, Color.White, 0.65f)
    }

    val panelChromeFloor = 3.15
    val pri = ColorContrast.ensureMinContrastAgainstAll(
        resolveRawPrimary(palette, forceVoid, rawInk),
        panelSurfaces,
        ColorContrast.WCAG_AA_TEXT,
    )
    val rawOutv = if (forceVoid) {
        ColorContrast.blend(pri, surf2, 0.55f)
    } else {
        palette.color("outv")
    }

    val trackFill = if (effectiveLight) {
        ColorContrast.blend(surf, Color.White, 0.55f)
    } else {
        ColorContrast.blend(bg, Color.Black, 0.35f)
    }
    val hudScrim = if (effectiveLight) {
        ColorContrast.blend(bg, Color.White, 0.20f)
    } else {
        ColorContrast.blend(bg, Color.Black, 0.15f)
    }
    val trackOutline = ColorContrast.ensureMinContrastAgainstAll(
        fg = rawOutv,
        backgrounds = listOf(bg, surf, surf2, trackFill, hudScrim),
        minRatio = panelChromeFloor,
    )
    val reticleHalo = ColorContrast.bestOnColor(
        container = pri,
        preferred = if (ColorContrast.relativeLuminance(pri) > 0.25) Color.Black else Color.White,
        alternate = ink,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )

    val mutedTabOnBackground = ColorContrast.ensureMinContrast(
        fg = ColorContrast.blend(ink, bg, 0.60f),
        bg = bg,
        minRatio = ColorContrast.WCAG_AA_CHROME,
    )
    val mutedOnSurface = ColorContrast.ensureMinContrastAgainstAll(
        fg = palette.optionalColor("muted") ?: ColorContrast.blend(ink2, surf, 0.20f),
        backgrounds = listOf(bg, surf, surfLowest, surfLow, surf2, surfHighest),
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )

    return LinkpointColors(
        ok = ok,
        warn = warn,
        info = info,
        sky1 = palette.color("sky1"),
        sky2 = palette.color("sky2"),
        ground = palette.color("gnd"),
        ground2 = palette.color("gnd2"),
        badge = badge,
        onBadge = onBadge,
        onOk = onOk,
        onWarn = onWarn,
        onInfo = onInfo,
        isLight = effectiveLight,
        overlayScrim = overlayScrim,
        onOverlayScrim = onOverlayScrim,
        specularHighlight = specularHighlight,
        trackFill = trackFill,
        trackOutline = trackOutline,
        hudScrim = hudScrim,
        reticleHalo = reticleHalo,
        mutedTabOnBackground = mutedTabOnBackground,
        mutedOnSurface = mutedOnSurface,
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun findDialogWindow(view: View): Window? {
    if (view is DialogWindowProvider) return view.window
    var current: ViewParent? = view.parent
    while (current != null) {
        if (current is DialogWindowProvider) return current.window
        current = current.parent
    }
    return null
}

/**
 * Synchronizes status and navigation bar icon contrast on the enclosing Compose
 * [DialogWindowProvider] window (dialogs, full-screen overlays, and Material 3 bottom sheets)
 * with [LocalLinkpoint.current.isLight], ensuring dark icons remain legible in light palettes
 * and custom light themes even when OS dark mode is active.
 */
@Composable
fun SyncDialogWindowSystemBars() {
    if (LocalInspectionMode.current) return
    val view = LocalView.current
    val isLightUi = LocalLinkpoint.current.isLight
    SideEffect {
        val window = findDialogWindow(view) ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = isLightUi
            isAppearanceLightNavigationBars = isLightUi
        }
    }
}

@Composable
fun LinkpointTheme(
    palette: PaletteDef,
    layout: LayoutPack = LayoutPacks.DEFAULT,
    customTheme: CustomTheme? = null,
    crtEffectsEnabled: Boolean = true,
    glassEffectsEnabled: Boolean = true,
    decorativeMotionAllowed: Boolean = true,
    largeTypeEnabled: Boolean = false,
    uiEffectsState: UiEffectsState? = null,
    content: @Composable () -> Unit,
) {
    val effectivePalette = remember(palette.key, palette.c, customTheme) {
        CustomThemeCodec.mergeWithPalette(palette, customTheme)
    }
    val scheme = remember(effectivePalette.key, effectivePalette.c, customTheme, layout.key) {
        buildLinkpointColorScheme(effectivePalette, layout)
    }
    val extra = remember(effectivePalette.key, effectivePalette.c, customTheme, layout.key) {
        buildLinkpointExtraColors(effectivePalette, layout)
    }
    val resolvedLook = remember(effectivePalette.key, effectivePalette.c, customTheme, layout.key) {
        LookResolver.resolve(layout, scheme, extra)
    }
    val reducedMotion = rememberReducedMotionEnabled()
    val effectivePowerSuspended = uiEffectsState?.powerOrThermalSuspended ?: false
    val expressiveAllowed = if (uiEffectsState != null) {
        uiEffectsState.decorativeAnimationsEnabled && !effectivePowerSuspended && !reducedMotion
    } else {
        decorativeMotionAllowed && !reducedMotion
    }
    val resolvedMotion = remember(
        layout.motionProfile,
        reducedMotion,
        effectivePowerSuspended,
        expressiveAllowed,
    ) {
        MotionResolver.resolve(
            motionProfile = layout.motionProfile,
            reducedMotion = reducedMotion,
            powerOrThermalSuspended = effectivePowerSuspended,
            expressiveAllowed = expressiveAllowed,
        )
    }
    val shapes = remember(layout.key) { LayoutPacks.shapesFor(layout) }
    val typography = remember(layout.key, largeTypeEnabled) { LayoutPacks.typographyFor(layout, largeTypeEnabled) }

    val view = LocalView.current
    val isInInspection = LocalInspectionMode.current
    val isLightUi = extra.isLight
    if (!isInInspection) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = isLightUi
                isAppearanceLightNavigationBars = isLightUi
            }
        }
    }

    val focusIndication = remember { LinkpointFocusIndication() }

    CompositionLocalProvider(
        LocalLinkpoint provides extra,
        LocalLinkpointLayout provides layout,
        LocalLinkpointLook provides resolvedLook,
        LocalLinkpointMotion provides resolvedMotion,
        LocalFocusRingShape provides resolvedLook.tileShape,
        LocalCrtEffectsEnabled provides crtEffectsEnabled,
        LocalGlassEffectsEnabled provides glassEffectsEnabled,
        LocalDecorativeMotionAllowed provides decorativeMotionAllowed,
        LocalLargeTypeEnabled provides largeTypeEnabled,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            shapes = shapes,
            typography = typography,
        ) {
            CompositionLocalProvider(
                LocalIndication provides focusIndication,
                content = content,
            )
        }
    }
}
