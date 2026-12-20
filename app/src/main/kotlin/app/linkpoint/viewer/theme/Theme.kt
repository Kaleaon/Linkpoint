package app.linkpoint.viewer.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.View
import android.view.ViewParent
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.WindowCompat
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import android.graphics.Color as AndroidColor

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

/** Active Material 3 [ColorScheme] mirrored for `CompositionLocalConsumerModifierNode` readers. */
internal val LocalLinkpointColorScheme = staticCompositionLocalOf<ColorScheme> { darkColorScheme() }

/** Active Material 3 [Shapes] mirrored for `CompositionLocalConsumerModifierNode` readers. */
internal val LocalLinkpointShapes = staticCompositionLocalOf<Shapes> { LayoutPacks.shapesFor(LayoutPacks.DEFAULT) }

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
 * Maximum translucent alpha permitted when tinting a surface with a `*Container` token.
 * Mid-alpha fills (`> 0.22f` and `< 1.0f`) composite into a luminance dead zone where neither
 * `on*Container` nor `onSurface`/`primary` meets WCAG 2.1 AA across all 128 palette modes.
 */
const val MAX_SUBTLE_CONTAINER_TINT_ALPHA: Float = 0.22f

/** Semantic container families backed by WCAG 2.1 AA contrast-verified pairs in [ColorScheme]. */
enum class ContainerTone {
    PRIMARY,
    SECONDARY,
    TERTIARY,
    ERROR,
}

/** Opaque container/content color pair verified at >= 4.5:1 WCAG 2.1 AA contrast. */
@Immutable
data class ContrastSafeContainerColors(
    val container: Color,
    val content: Color,
)

/**
 * Returns an opaque, WCAG 2.1 AA contrast-verified `(container, content)` pair for
 * high-emphasis surfaces (active shell tabs, alert banners, status cards, and badges).
 */
fun ColorScheme.opaqueContainerColors(tone: ContainerTone): ContrastSafeContainerColors = when (tone) {
    ContainerTone.PRIMARY -> ContrastSafeContainerColors(
        container = primaryContainer.copy(alpha = 1f),
        content = onPrimaryContainer.copy(alpha = 1f),
    )

    ContainerTone.SECONDARY -> ContrastSafeContainerColors(
        container = secondaryContainer.copy(alpha = 1f),
        content = onSecondaryContainer.copy(alpha = 1f),
    )

    ContainerTone.TERTIARY -> ContrastSafeContainerColors(
        container = tertiaryContainer.copy(alpha = 1f),
        content = onTertiaryContainer.copy(alpha = 1f),
    )

    ContainerTone.ERROR -> ContrastSafeContainerColors(
        container = errorContainer.copy(alpha = 1f),
        content = onErrorContainer.copy(alpha = 1f),
    )
}

/**
 * Returns a subtle translucent container tint capped at [MAX_SUBTLE_CONTAINER_TINT_ALPHA] (`0.22f`)
 * and verified via Porter-Duff SrcOver compositing over both [ColorScheme.surface] and
 * [ColorScheme.surfaceContainerHigh] to maintain >= 4.5:1 WCAG 2.1 AA contrast against
 * [ColorScheme.onSurface], [ColorScheme.onSurfaceVariant], [ColorScheme.primary], and the
 * tone-matching accent foreground ([ColorScheme.secondary], [ColorScheme.tertiary], or
 * [ColorScheme.error]).
 */
fun ColorScheme.subtleContainerTint(
    tone: ContainerTone,
    alpha: Float = MAX_SUBTLE_CONTAINER_TINT_ALPHA,
): Color {
    val baseContainer = when (tone) {
        ContainerTone.PRIMARY -> primaryContainer
        ContainerTone.SECONDARY -> secondaryContainer
        ContainerTone.TERTIARY -> tertiaryContainer
        ContainerTone.ERROR -> errorContainer
    }.copy(alpha = 1f)
    val cappedAlpha = alpha.coerceIn(0f, MAX_SUBTLE_CONTAINER_TINT_ALPHA)
    if (cappedAlpha <= 0f) return baseContainer.copy(alpha = 0f)

    val backdrops = listOf(surface, surfaceContainerHigh)
    val foregrounds = when (tone) {
        ContainerTone.PRIMARY -> listOf(onSurface, onSurfaceVariant, primary)
        ContainerTone.SECONDARY -> listOf(onSurface, onSurfaceVariant, primary, secondary)
        ContainerTone.TERTIARY -> listOf(onSurface, onSurfaceVariant, primary, tertiary)
        ContainerTone.ERROR -> listOf(onSurface, onSurfaceVariant, primary, error)
    }
    fun meetsAa(candidateAlpha: Float): Boolean {
        val tint = baseContainer.copy(alpha = candidateAlpha)
        for (bg in backdrops) {
            val composited = ColorContrast.compositeOver(tint, bg)
            for (fg in foregrounds) {
                if (ColorContrast.contrastRatio(fg, composited) < ColorContrast.WCAG_AA_TEXT) {
                    return false
                }
            }
        }
        return true
    }

    if (meetsAa(cappedAlpha)) {
        return baseContainer.copy(alpha = cappedAlpha)
    }

    var lo = 0f
    var hi = cappedAlpha
    repeat(10) {
        val mid = (lo + hi) * 0.5f
        if (meetsAa(mid)) lo = mid else hi = mid
    }
    return baseContainer.copy(alpha = lo)
}

/**
 * Default target translucent alpha for inactive inline transcript search highlights.
 * Clamped downward per palette via [ColorScheme.searchHighlightColors] so both
 * [ColorScheme.onSurface] and [ColorScheme.onSurfaceVariant] text maintain >= 4.5:1 WCAG 2.1 AA
 * contrast across all four chat surfaces.
 */
const val DEFAULT_SEARCH_HIGHLIGHT_INACTIVE_ALPHA: Float = 0.25f

/**
 * Minimum translucent alpha that still produces a visually discernible inactive search highlight
 * before falling back to an opaque contrast-verified container/content pair.
 */
const val MIN_VISIBLE_SEARCH_HIGHLIGHT_ALPHA: Float = 0.08f

/**
 * Contrast-verified color tokens for inline transcript search highlights.
 *
 * For inactive matches, [inactiveBackground] is normally a translucent tint derived from
 * [ColorScheme.secondary] with [inactiveForeground] set to [Color.Unspecified] so host text
 * colors (`onSurface`, `onSurfaceVariant`, or inline link color) stay intact at >= 4.5:1 WCAG 2.1 AA
 * contrast over `surface`, `surfaceContainerLow`, `surfaceContainer`, and `surfaceContainerHigh`.
 * When no visible translucent alpha meets 4.5:1, [inactiveBackground] and [inactiveForeground]
 * fall back to an opaque contrast-verified pair (`secondaryContainer` / `onSecondaryContainer`).
 */
@Immutable
data class SearchHighlightColors(
    val inactiveBackground: Color,
    val inactiveForeground: Color,
    val activeBackground: Color,
    val activeForeground: Color,
)

/**
 * Resolves pure-Kotlin WCAG 2.1 AA contrast-verified active and inactive inline search highlight
 * colors across [ColorScheme.surface], [ColorScheme.surfaceContainerLow],
 * [ColorScheme.surfaceContainer], and [ColorScheme.surfaceContainerHigh].
 */
fun ColorScheme.searchHighlightColors(
    targetInactiveAlpha: Float = DEFAULT_SEARCH_HIGHLIGHT_INACTIVE_ALPHA,
): SearchHighlightColors {
    val activeBg = secondary.copy(alpha = 1f)
    val activeFg = if (ColorContrast.contrastRatio(onSecondary, activeBg) >= ColorContrast.WCAG_AA_TEXT) {
        onSecondary.copy(alpha = 1f)
    } else {
        ColorContrast.bestOnColor(activeBg, onSecondary, onSurface, ColorContrast.WCAG_AA_TEXT)
    }

    val cappedAlpha = targetInactiveAlpha.coerceIn(0f, DEFAULT_SEARCH_HIGHLIGHT_INACTIVE_ALPHA)
    val backdrops = listOf(surface, surfaceContainerLow, surfaceContainer, surfaceContainerHigh)
    val foregrounds = listOf(onSurface, onSurfaceVariant)

    fun meetsAa(candidateAlpha: Float): Boolean {
        val tint = activeBg.copy(alpha = candidateAlpha)
        for (bg in backdrops) {
            val composited = ColorContrast.compositeOver(tint, bg)
            for (fg in foregrounds) {
                if (ColorContrast.contrastRatio(fg, composited) < ColorContrast.WCAG_AA_TEXT) {
                    return false
                }
            }
        }
        return true
    }

    val resolvedAlpha = when {
        cappedAlpha <= 0f -> 0f

        meetsAa(cappedAlpha) -> cappedAlpha

        else -> {
            var lo = 0f
            var hi = cappedAlpha
            repeat(10) {
                val mid = (lo + hi) * 0.5f
                if (meetsAa(mid)) lo = mid else hi = mid
            }
            lo
        }
    }

    val candidateTint = activeBg.copy(alpha = resolvedAlpha)
    return if (candidateTint.alpha >= MIN_VISIBLE_SEARCH_HIGHLIGHT_ALPHA && meetsAa(candidateTint.alpha)) {
        SearchHighlightColors(
            inactiveBackground = candidateTint,
            inactiveForeground = Color.Unspecified,
            activeBackground = activeBg,
            activeForeground = activeFg,
        )
    } else {
        val fallback = opaqueContainerColors(ContainerTone.SECONDARY)
        SearchHighlightColors(
            inactiveBackground = fallback.container,
            inactiveForeground = fallback.content,
            activeBackground = activeBg,
            activeForeground = activeFg,
        )
    }
}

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

private data class ResolvedThemeSurfaces(
    val forceVoid: Boolean,
    val effectiveLight: Boolean,
    val bg: Color,
    val surf: Color,
    val surf2: Color,
    val rawInk: Color,
    val rawInk2: Color,
    val surfLowest: Color,
    val surfLow: Color,
    val surfDefault: Color,
    val surfHigh: Color,
    val surfHighest: Color,
    val surfDim: Color,
    val surfBright: Color,
    val panelSurfaces: List<Color>,
    val textSurfaces: List<Color>,
    val borderSurfaces: List<Color>,
    val mutedSurfaces: List<Color>,
)

private fun resolveThemeSurfaces(
    palette: PaletteDef,
    layout: LayoutPack,
): ResolvedThemeSurfaces {
    val forceVoid = layout.useVoidBackground
    val effectiveLight = palette.light && !forceVoid

    val bg = if (forceVoid) Color(0xFF000000) else palette.color("bg")
    val surf = if (forceVoid) Color(0xFF0E0E14) else palette.color("surf")
    val surf2 = if (forceVoid) {
        Color(0xFF1A1A24)
    } else {
        palette.surfaceContainerHigh?.let(::Color) ?: palette.color("surf2")
    }

    val rawInk = if (forceVoid && palette.light) Color(0xFFF4F6FA) else palette.color("ink")
    val rawInk2 = if (forceVoid && palette.light) Color(0xFFC2C9D6) else palette.color("ink2")

    val panelSurfaces = listOf(bg, surf, surf2)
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
    val surfDefault = if (!forceVoid && palette.surfaceContainer != null) {
        Color(palette.surfaceContainer)
    } else {
        surf
    }
    val surfHigh = if (!forceVoid && palette.surfaceContainerHigh != null) {
        Color(palette.surfaceContainerHigh)
    } else {
        surf2
    }
    val surfHighest = if (!forceVoid && palette.surfaceContainerHighest != null) {
        Color(palette.surfaceContainerHighest)
    } else if (effectiveLight) {
        ColorContrast.blend(surf2, baseInk, 0.08f)
    } else {
        ColorContrast.blend(surf2, baseInk, 0.10f)
    }
    val surfDim = if (!forceVoid && palette.surfaceDim != null) {
        Color(palette.surfaceDim)
    } else if (effectiveLight) {
        ColorContrast.blend(bg, baseInk, 0.06f)
    } else {
        bg
    }
    val surfBright = if (!forceVoid && palette.surfaceBright != null) {
        Color(palette.surfaceBright)
    } else if (effectiveLight) {
        Color.White
    } else {
        surfHighest
    }

    val textSurfaces = listOf(bg, surf, surfDefault, surf2, surfHighest, surfBright, surfDim)
    val borderSurfaces = listOf(bg, surf, surf2, surfHighest, surfBright, surfDim)
    val mutedSurfaces = listOf(bg, surf, surfLowest, surfLow, surfDefault, surf2, surfHighest, surfBright, surfDim)

    return ResolvedThemeSurfaces(
        forceVoid = forceVoid,
        effectiveLight = effectiveLight,
        bg = bg,
        surf = surf,
        surf2 = surf2,
        rawInk = rawInk,
        rawInk2 = rawInk2,
        surfLowest = surfLowest,
        surfLow = surfLow,
        surfDefault = surfDefault,
        surfHigh = surfHigh,
        surfHighest = surfHighest,
        surfDim = surfDim,
        surfBright = surfBright,
        panelSurfaces = panelSurfaces,
        textSurfaces = textSurfaces,
        borderSurfaces = borderSurfaces,
        mutedSurfaces = mutedSurfaces,
    )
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
    val surfaces = resolveThemeSurfaces(palette, layout)
    val forceVoid = surfaces.forceVoid
    val effectiveLight = surfaces.effectiveLight
    val rawBg = surfaces.bg
    val rawSurf = surfaces.surf
    val rawSurf2 = surfaces.surf2
    val rawInk = surfaces.rawInk
    val rawInk2 = surfaces.rawInk2
    val textSurfaces = surfaces.textSurfaces
    val panelChromeFloor = 3.15

    val ink = ColorContrast.ensureMinContrastAgainstAll(rawInk, textSurfaces, ColorContrast.WCAG_AA_TEXT)
    val ink2 = ColorContrast.ensureMinContrastAgainstAll(rawInk2, textSurfaces, ColorContrast.WCAG_AA_TEXT)

    val pri = ColorContrast.ensureMinContrastAgainstAll(
        resolveRawPrimary(palette, forceVoid, rawInk),
        textSurfaces,
        ColorContrast.WCAG_AA_TEXT,
    )
    val onPri = ColorContrast.bestOnColor(pri, palette.color("onpri"), ink, ColorContrast.WCAG_AA_TEXT)

    val rawPriC = if (forceVoid && palette.light) ColorContrast.blend(pri, rawBg, 0.72f) else palette.color("priC")
    val onPriC = ColorContrast.bestOnColor(rawPriC, palette.color("onpriC"), ink, ColorContrast.WCAG_AA_TEXT)

    val sec = ColorContrast.ensureMinContrastAgainstAll(palette.color("sec"), textSurfaces, ColorContrast.WCAG_AA_TEXT)
    val onSec = ColorContrast.bestOnColor(sec, palette.color("onsec"), ink, ColorContrast.WCAG_AA_TEXT)

    val rawSecContainer = if (effectiveLight) {
        ColorContrast.blend(sec, rawSurf, 0.76f)
    } else {
        ColorContrast.blend(sec, rawSurf2, 0.65f)
    }
    val secContainer = if (ColorContrast.contrastRatio(ink, ColorContrast.blend(rawSurf, rawSecContainer, 0.60f)) < ColorContrast.WCAG_AA_TEXT) {
        var candidate = rawSecContainer
        var step = 0.05f
        while (step <= 1.0f && ColorContrast.contrastRatio(ink, ColorContrast.blend(rawSurf, candidate, 0.60f)) < ColorContrast.WCAG_AA_TEXT) {
            candidate = ColorContrast.blend(rawSecContainer, rawSurf, step)
            step += 0.05f
        }
        candidate
    } else {
        rawSecContainer
    }
    val onSecContainer = ColorContrast.bestOnColor(secContainer, ink, rawBg, ColorContrast.WCAG_AA_TEXT)

    val tert = ColorContrast.ensureMinContrastAgainstAll(palette.color("sec2"), textSurfaces, ColorContrast.WCAG_AA_TEXT)
    val onTert = ColorContrast.bestOnColor(tert, rawBg, ink, ColorContrast.WCAG_AA_TEXT)

    val tertContainer = if (effectiveLight) {
        ColorContrast.blend(tert, rawSurf, 0.78f)
    } else {
        ColorContrast.blend(tert, rawSurf2, 0.68f)
    }
    val onTertContainer = ColorContrast.bestOnColor(tertContainer, ink, rawBg, ColorContrast.WCAG_AA_TEXT)

    val clampedErr = ColorContrast.ensureMinContrastAgainstAll(palette.color("err"), textSurfaces, ColorContrast.WCAG_AA_TEXT)
    val err = ColorContrast.ensureStatusDistinctFromAnchor(
        status = clampedErr,
        anchor = pri,
        backgrounds = textSurfaces,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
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
    val outv = ColorContrast.ensureMinContrastAgainstAll(rawOutv, surfaces.borderSurfaces, panelChromeFloor)

    // Decoupled from surfaceContainerHigh (rawSurf2) so recessed track/chip surfaces
    // never collapse to 1.00:1 against elevated panels.
    val surfVariant = if (effectiveLight) {
        ColorContrast.blend(rawSurf, Color.White, 0.45f)
    } else {
        ColorContrast.blend(rawBg, rawSurf, 0.45f)
    }

    val inverseSurface = ink
    val inverseOnSurface = ColorContrast.bestOnColor(inverseSurface, rawBg, rawSurf, ColorContrast.WCAG_AA_TEXT)
    val inversePrimary = ColorContrast.ensureMinContrast(pri, inverseSurface, ColorContrast.WCAG_AA_TEXT)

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
        surfaceBright = surfaces.surfBright,
        surfaceDim = surfaces.surfDim,
        surfaceContainerLowest = surfaces.surfLowest,
        surfaceContainerLow = surfaces.surfLow,
        surfaceContainer = surfaces.surfDefault,
        surfaceContainerHigh = surfaces.surfHigh,
        surfaceContainerHighest = surfaces.surfHighest,
    )
}

/**
 * Pure, unit-testable extra Linkpoint semantic tokens builder with automatic WCAG contrast.
 */
fun buildLinkpointExtraColors(
    palette: PaletteDef,
    layout: LayoutPack = LayoutPacks.DEFAULT,
): LinkpointColors {
    val surfaces = resolveThemeSurfaces(palette, layout)
    val forceVoid = surfaces.forceVoid
    val effectiveLight = surfaces.effectiveLight
    val bg = surfaces.bg
    val surf = surfaces.surf
    val surf2 = surfaces.surf2
    val rawInk = surfaces.rawInk
    val rawInk2 = surfaces.rawInk2
    val panelSurfaces = surfaces.panelSurfaces
    val textSurfaces = surfaces.textSurfaces

    val ink = ColorContrast.ensureMinContrastAgainstAll(rawInk, textSurfaces, ColorContrast.WCAG_AA_TEXT)
    val ink2 = ColorContrast.ensureMinContrastAgainstAll(rawInk2, textSurfaces, ColorContrast.WCAG_AA_TEXT)

    val ok = ColorContrast.ensureMinContrastAgainstAll(palette.color("ok"), textSurfaces, ColorContrast.WCAG_AA_TEXT)
    val clampedWarn = ColorContrast.ensureMinContrastAgainstAll(palette.color("warn"), textSurfaces, ColorContrast.WCAG_AA_TEXT)
    val warn = ColorContrast.ensureStatusDistinctFromAnchor(
        status = clampedWarn,
        anchor = ok,
        backgrounds = textSurfaces,
        minHueDeg = ColorContrast.STATUS_WARN_PAIR_MIN_HUE_DEG,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
    val info = ColorContrast.ensureMinContrastAgainstAll(palette.color("info"), textSurfaces, ColorContrast.WCAG_AA_TEXT)
    val badge = ColorContrast.ensureMinContrastAgainstAll(palette.color("bdg"), panelSurfaces, ColorContrast.WCAG_AA_CHROME)
    val onBadge = ColorContrast.bestOnColor(badge, palette.color("onbdg"), ink, ColorContrast.WCAG_AA_TEXT)
    val onOk = ColorContrast.bestOnColor(ok, palette.optionalColor("onok") ?: bg, ink, ColorContrast.WCAG_AA_TEXT)
    val onWarn = ColorContrast.bestOnColor(warn, palette.optionalColor("onwarn") ?: bg, ink, ColorContrast.WCAG_AA_TEXT)
    val onInfo = ColorContrast.bestOnColor(info, bg, ink, ColorContrast.WCAG_AA_TEXT)
    val overlayScrim = if (effectiveLight) {
        ColorContrast.blend(ink, Color.Black, 0.65f)
    } else {
        ColorContrast.blend(bg, Color.Black, 0.55f)
    }
    val onOverlayScrim = ColorContrast.bestOnColor(
        overlayScrim,
        Color.White,
        ink,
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
        textSurfaces,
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
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
    val mutedOnSurface = ColorContrast.ensureMinContrastAgainstAll(
        fg = palette.optionalColor("muted") ?: ColorContrast.blend(ink2, surf, 0.20f),
        backgrounds = surfaces.mutedSurfaces,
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

internal fun systemBarStyleFor(isLightUi: Boolean): SystemBarStyle = if (isLightUi) {
    SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
} else {
    SystemBarStyle.dark(AndroidColor.TRANSPARENT)
}

/**
 * Configures transparent edge-to-edge system bars before Compose mounts so the initial frame
 * never draws default OS light/dark scrims. [LinkpointTheme] reconciles the final palette-driven
 * [SystemBarStyle] as soon as composition runs.
 */
internal fun ComponentActivity.enableTransparentEdgeToEdge() {
    val transparentBarStyle = SystemBarStyle.auto(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
    enableEdgeToEdge(
        statusBarStyle = transparentBarStyle,
        navigationBarStyle = transparentBarStyle,
    )
    window.isNavigationBarContrastEnforced = false
}

/**
 * Re-resolves `android:windowBackground` after a handled configuration change.
 * MainActivity and BubbleChatActivity declare `uiMode` in `android:configChanges`,
 * so a system dark/light flip does not recreate them and the window background
 * resolved from the theme at creation (values/ vs values-night/ window_background)
 * would otherwise stay in the old mode behind the Compose UI. Reading the color
 * again here resolves it against the new configuration.
 */
internal fun ComponentActivity.refreshWindowBackgroundForConfigChange() {
    window.setBackgroundDrawable(
        ContextCompat.getColor(this, R.color.window_background).toDrawable(),
    )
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
    val uiMode = LocalConfiguration.current.uiMode
    DisposableEffect(view, isLightUi, uiMode) {
        val window = findDialogWindow(view)
        if (window != null) {
            window.isNavigationBarContrastEnforced = false
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = isLightUi
                isAppearanceLightNavigationBars = isLightUi
            }
        }
        onDispose {}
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
    val uiMode = LocalConfiguration.current.uiMode
    val isLightUi = extra.isLight
    if (!isInInspection) {
        DisposableEffect(view, isLightUi, uiMode) {
            val activity = view.context.findActivity()
            if (activity != null) {
                val barStyle = systemBarStyleFor(isLightUi)
                if (activity is ComponentActivity) {
                    activity.enableEdgeToEdge(
                        statusBarStyle = barStyle,
                        navigationBarStyle = barStyle,
                    )
                } else {
                    WindowCompat.getInsetsController(activity.window, view).apply {
                        isAppearanceLightStatusBars = isLightUi
                        isAppearanceLightNavigationBars = isLightUi
                    }
                }
                activity.window.isNavigationBarContrastEnforced = false
            }
            onDispose {}
        }
    }

    val focusIndication = remember { LinkpointFocusIndication() }

    CompositionLocalProvider(
        LocalLinkpoint provides extra,
        LocalLinkpointColorScheme provides scheme,
        LocalLinkpointShapes provides shapes,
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

/** Default primary focus ring stroke width (WCAG 2.2 SC 2.4.13 / Linkpoint layout standard). */
val DEFAULT_FOCUS_RING_WIDTH: Dp = 2.dp

/** Default contrasting separation halo width on each side of the primary focus ring. */
val DEFAULT_FOCUS_HALO_WIDTH: Dp = 1.dp

/**
 * Per-control shape override for [LinkpointFocusIndication].
 *
 * Provided as [ResolvedLook.tileShape] by [LinkpointTheme] and overridden by controls with
 * specialized shapes (pill buttons, chips, segmented tabs, circular icon buttons, cards). When
 * `null`, [LinkpointFocusIndication] falls back to `LocalLinkpointLook.current.tileShape`.
 */
val LocalFocusRingShape = compositionLocalOf<Shape?> { null }

/**
 * Computes an inset [Outline] shrunk by [insetPx] on all sides so that a centered stroke of width
 * `insetPx * 2f` stays strictly inside `[0, size.width] x [0, size.height]`.
 *
 * Returns `null` when [size] is too small to inset safely (callers should fall back to drawing
 * on the un-inset outline).
 */
internal fun computeInsetFocusOutline(
    shape: Shape,
    size: Size,
    layoutDirection: LayoutDirection,
    density: Density,
    insetPx: Float,
): Pair<Outline, Boolean>? {
    val insetWidth = size.width - insetPx * 2f
    val insetHeight = size.height - insetPx * 2f
    if (insetWidth <= 0f || insetHeight <= 0f) return null

    return when (val baseOutline = shape.createOutline(size, layoutDirection, density)) {
        is Outline.Rectangle -> {
            val rect = baseOutline.rect
            val insetRect = Rect(
                left = rect.left + insetPx,
                top = rect.top + insetPx,
                right = rect.right - insetPx,
                bottom = rect.bottom - insetPx,
            )
            Outline.Rectangle(insetRect) to false
        }

        is Outline.Rounded -> {
            val rr = baseOutline.roundRect
            val insetRoundRect = RoundRect(
                left = rr.left + insetPx,
                top = rr.top + insetPx,
                right = rr.right - insetPx,
                bottom = rr.bottom - insetPx,
                topLeftCornerRadius = rr.topLeftCornerRadius.shrinkBy(insetPx),
                topRightCornerRadius = rr.topRightCornerRadius.shrinkBy(insetPx),
                bottomRightCornerRadius = rr.bottomRightCornerRadius.shrinkBy(insetPx),
                bottomLeftCornerRadius = rr.bottomLeftCornerRadius.shrinkBy(insetPx),
            )
            Outline.Rounded(insetRoundRect) to false
        }

        is Outline.Generic -> {
            val shrunkOutline = shape.createOutline(
                size = Size(insetWidth, insetHeight),
                layoutDirection = layoutDirection,
                density = density,
            )
            shrunkOutline to true
        }
    }
}

private fun CornerRadius.shrinkBy(insetPx: Float): CornerRadius = CornerRadius(
    x = (x - insetPx).coerceAtLeast(0f),
    y = (y - insetPx).coerceAtLeast(0f),
)

/**
 * Draws a WCAG 2.2 SC 2.4.7 / SC 1.4.11 / SC 2.4.13 two-color focus indicator ([ringWidth] primary
 * ring backed by a [haloWidth] contrasting halo on both sides) inset by half the total stroke width
 * so the outer halo never clips when a container calls `clip()` before `clickable()`, `selectable()`,
 * or `toggleable()`.
 */
fun DrawScope.drawInsetFocusRing(
    shape: Shape,
    ringColor: Color,
    haloColor: Color,
    ringWidth: Dp = DEFAULT_FOCUS_RING_WIDTH,
    haloWidth: Dp = DEFAULT_FOCUS_HALO_WIDTH,
) {
    val ringPx = ringWidth.toPx()
    val haloPx = haloWidth.toPx()
    val haloStrokePx = ringPx + haloPx * 2f
    val insetPx = haloStrokePx / 2f

    val computed = computeInsetFocusOutline(
        shape = shape,
        size = size,
        layoutDirection = layoutDirection,
        density = this,
        insetPx = insetPx,
    )

    if (computed == null) {
        val fallbackOutline = shape.createOutline(size, layoutDirection, this)
        drawOutline(
            outline = fallbackOutline,
            color = haloColor,
            style = Stroke(width = haloStrokePx),
        )
        drawOutline(
            outline = fallbackOutline,
            color = ringColor,
            style = Stroke(width = ringPx),
        )
        return
    }

    val (outline, needsTranslation) = computed
    if (needsTranslation) {
        translate(left = insetPx, top = insetPx) {
            drawOutline(
                outline = outline,
                color = haloColor,
                style = Stroke(width = haloStrokePx),
            )
            drawOutline(
                outline = outline,
                color = ringColor,
                style = Stroke(width = ringPx),
            )
        }
    } else {
        drawOutline(
            outline = outline,
            color = haloColor,
            style = Stroke(width = haloStrokePx),
        )
        drawOutline(
            outline = outline,
            color = ringColor,
            style = Stroke(width = ringPx),
        )
    }
}

/**
 * Global Compose Foundation [IndicationNodeFactory] installed into `LocalIndication` by
 * [LinkpointTheme].
 *
 * Delegates pointer ripples to Material 3 [ripple] while drawing a contrast-verified inset
 * two-color focus ring ([ResolvedLook.focusRingColor] + [ResolvedLook.focusRingHaloColor]) when
 * [FocusInteraction.Focus] is active on the control's [InteractionSource].
 */
@Immutable
class LinkpointFocusIndication(
    private val rippleFactory: IndicationNodeFactory = ripple(),
    private val ringWidth: Dp = DEFAULT_FOCUS_RING_WIDTH,
    private val haloWidth: Dp = DEFAULT_FOCUS_HALO_WIDTH,
) : IndicationNodeFactory {

    override fun create(interactionSource: InteractionSource): DelegatableNode = LinkpointFocusIndicationNode(
        interactionSource = interactionSource,
        rippleFactory = rippleFactory,
        ringWidth = ringWidth,
        haloWidth = haloWidth,
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LinkpointFocusIndication) return false
        return rippleFactory == other.rippleFactory &&
            ringWidth == other.ringWidth &&
            haloWidth == other.haloWidth
    }

    override fun hashCode(): Int {
        var result = rippleFactory.hashCode()
        result = 31 * result + ringWidth.hashCode()
        result = 31 * result + haloWidth.hashCode()
        return result
    }
}

private class LinkpointFocusIndicationNode(
    interactionSource: InteractionSource,
    rippleFactory: IndicationNodeFactory,
    ringWidth: Dp,
    haloWidth: Dp,
) : DelegatingNode() {
    init {
        val _ = delegate(
            LinkpointFocusRingNode(
                interactionSource = interactionSource,
                shapeOverride = null,
                ringWidth = ringWidth,
                haloWidth = haloWidth,
            ),
        )
        val _ = delegate(rippleFactory.create(interactionSource))
    }
}

/**
 * `Modifier.Node`-based focus-ring-only indicator for Material 3 wrappers (`Button`, `FilterChip`,
 * `AssistChip`, clickable `Surface`, `NavigationRailItem`, `NavigationBarItem`) that manage their
 * own ripple indication internally and therefore do not read `LocalIndication`.
 *
 * Adds zero `Modifier.composed` allocations per frame and reads [LocalLinkpointLook] and
 * [LocalFocusRingShape] in the draw phase.
 */
fun Modifier.linkpointFocusRingIndicator(
    interactionSource: InteractionSource,
    shape: Shape? = null,
    ringWidth: Dp = DEFAULT_FOCUS_RING_WIDTH,
    haloWidth: Dp = DEFAULT_FOCUS_HALO_WIDTH,
): Modifier = this then LinkpointFocusRingElement(
    interactionSource = interactionSource,
    shapeOverride = shape,
    ringWidth = ringWidth,
    haloWidth = haloWidth,
)

private data class LinkpointFocusRingElement(
    val interactionSource: InteractionSource,
    val shapeOverride: Shape?,
    val ringWidth: Dp,
    val haloWidth: Dp,
) : ModifierNodeElement<LinkpointFocusRingNode>() {

    override fun create(): LinkpointFocusRingNode = LinkpointFocusRingNode(
        interactionSource = interactionSource,
        shapeOverride = shapeOverride,
        ringWidth = ringWidth,
        haloWidth = haloWidth,
    )

    override fun update(node: LinkpointFocusRingNode) {
        node.update(
            interactionSource = interactionSource,
            shapeOverride = shapeOverride,
            ringWidth = ringWidth,
            haloWidth = haloWidth,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "linkpointFocusRingIndicator"
        properties["interactionSource"] = interactionSource
        properties["shape"] = shapeOverride
        properties["ringWidth"] = ringWidth
        properties["haloWidth"] = haloWidth
    }
}

internal class LinkpointFocusRingNode(
    private var interactionSource: InteractionSource,
    private var shapeOverride: Shape?,
    private var ringWidth: Dp,
    private var haloWidth: Dp,
) : Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {

    private var isFocused: Boolean = false
    private var focusJob: Job? = null

    override fun onAttach() {
        startCollectingFocus()
    }

    override fun onDetach() {
        focusJob?.cancel()
        focusJob = null
        isFocused = false
    }

    fun update(
        interactionSource: InteractionSource,
        shapeOverride: Shape?,
        ringWidth: Dp,
        haloWidth: Dp,
    ) {
        val sourceChanged = this.interactionSource != interactionSource
        val visualChanged = this.shapeOverride != shapeOverride ||
            this.ringWidth != ringWidth ||
            this.haloWidth != haloWidth

        this.interactionSource = interactionSource
        this.shapeOverride = shapeOverride
        this.ringWidth = ringWidth
        this.haloWidth = haloWidth

        if (sourceChanged && isAttached) {
            focusJob?.cancel()
            if (isFocused) {
                isFocused = false
                invalidateDraw()
            }
            startCollectingFocus()
        } else if (visualChanged && isAttached) {
            invalidateDraw()
        }
    }

    private fun startCollectingFocus() {
        val source = interactionSource
        focusJob = coroutineScope.launch {
            var focusCount = 0
            source.interactions.collect { interaction ->
                when (interaction) {
                    is FocusInteraction.Focus -> focusCount++
                    is FocusInteraction.Unfocus -> focusCount = (focusCount - 1).coerceAtLeast(0)
                }
                val focusedNow = focusCount > 0
                if (isFocused != focusedNow) {
                    isFocused = focusedNow
                    invalidateDraw()
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (isFocused) {
            val look = currentValueOf(LocalLinkpointLook)
            val resolvedShape = shapeOverride ?: currentValueOf(LocalFocusRingShape) ?: look.tileShape
            drawInsetFocusRing(
                shape = resolvedShape,
                ringColor = look.focusRingColor,
                haloColor = look.focusRingHaloColor,
                ringWidth = ringWidth,
                haloWidth = haloWidth,
            )
        }
    }
}
