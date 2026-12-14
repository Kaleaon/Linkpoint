package app.linkpoint.viewer.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * WCAG 2.1 contrast and hue-preserving colour adjustment helpers (design §7).
 *
 * Pure Kotlin / Compose Color math with zero Android framework calls so it can
 * be exhaustively unit-tested across all 24 palettes × 6 layout packs on the JVM.
 */
object ColorContrast {
    const val WCAG_AA_TEXT = 4.5
    const val WCAG_AA_CHROME = 3.0

    private fun linearize(channel: Float): Double {
        val c = channel.coerceIn(0f, 1f).toDouble()
        return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    /** Relative luminance per WCAG 2.1 (0.0 black .. 1.0 white). */
    fun relativeLuminance(color: Color): Double = 0.2126 * linearize(color.red) +
        0.7152 * linearize(color.green) +
        0.0722 * linearize(color.blue)

    /** Contrast ratio in [1.0, 21.0] between two opaque colours. */
    fun contrastRatio(a: Color, b: Color): Double {
        val la = relativeLuminance(a)
        val lb = relativeLuminance(b)
        val hi = max(la, lb)
        val lo = min(la, lb)
        return (hi + 0.05) / (lo + 0.05)
    }

    /** Blend [a] toward [b] by [fraction] in [0, 1]. */
    fun blend(a: Color, b: Color, fraction: Float): Color = lerp(a, b, fraction.coerceIn(0f, 1f)).copy(alpha = 1f)

    /**
     * Adjusts [fg] in lightness (blending toward white or black to preserve hue)
     * until its contrast ratio against [bg] is at least [minRatio].
     *
     * Returns [fg] untouched if it already meets [minRatio].
     */
    fun ensureMinContrast(fg: Color, bg: Color, minRatio: Double = WCAG_AA_TEXT): Color {
        val opaqueFg = fg.copy(alpha = 1f)
        val opaqueBg = bg.copy(alpha = 1f)
        if (contrastRatio(opaqueFg, opaqueBg) >= minRatio) return opaqueFg

        val bgLum = relativeLuminance(opaqueBg)
        val towardWhite = searchToward(opaqueFg, Color.White, opaqueBg, minRatio)
        val towardBlack = searchToward(opaqueFg, Color.Black, opaqueBg, minRatio)

        val preferLight = bgLum < 0.35
        val primaryCandidate = if (preferLight) towardWhite else towardBlack
        val fallbackCandidate = if (preferLight) towardBlack else towardWhite

        if (primaryCandidate != null) return primaryCandidate
        if (fallbackCandidate != null) return fallbackCandidate

        // Neither direction reached minRatio (e.g. mid-grey bg with high threshold): pick maximum contrast.
        return if (contrastRatio(Color.White, opaqueBg) >= contrastRatio(Color.Black, opaqueBg)) {
            Color.White
        } else {
            Color.Black
        }
    }

    /**
     * Adjusts [fg] so it meets [minRatio] against BOTH [bg1] and [bg2]
     * (e.g. screen `bg` and elevated `surf`), preserving hue where possible.
     */
    fun ensureMinContrastAgainstBoth(
        fg: Color,
        bg1: Color,
        bg2: Color,
        minRatio: Double = WCAG_AA_TEXT,
    ): Color = ensureMinContrastAgainstAll(fg, listOf(bg1, bg2), minRatio)

    /**
     * Adjusts [fg] in lightness (blending toward white or black to preserve hue)
     * until its contrast ratio against every surface in [backgrounds] is at least [minRatio].
     */
    fun ensureMinContrastAgainstAll(
        fg: Color,
        backgrounds: List<Color>,
        minRatio: Double = WCAG_AA_TEXT,
    ): Color {
        val opaqueFg = fg.copy(alpha = 1f)
        if (backgrounds.isEmpty()) return opaqueFg
        val bgs = backgrounds.map { it.copy(alpha = 1f) }
        if (bgs.all { contrastRatio(opaqueFg, it) >= minRatio }) {
            return opaqueFg
        }

        val avgLum = bgs.sumOf { relativeLuminance(it) } / bgs.size.toDouble()
        val towardWhite = searchTowardAll(opaqueFg, Color.White, bgs, minRatio)
        val towardBlack = searchTowardAll(opaqueFg, Color.Black, bgs, minRatio)

        val preferLight = avgLum < 0.35
        val primaryCandidate = if (preferLight) towardWhite else towardBlack
        val fallbackCandidate = if (preferLight) towardBlack else towardWhite

        if (primaryCandidate != null) return primaryCandidate
        if (fallbackCandidate != null) return fallbackCandidate

        val whiteMin = bgs.minOf { contrastRatio(Color.White, it) }
        val blackMin = bgs.minOf { contrastRatio(Color.Black, it) }
        return if (whiteMin >= blackMin) Color.White else Color.Black
    }

    /**
     * Picks the best legible foreground on [container]: keeps [preferred] if it meets
     * [minRatio], otherwise tries [alternate], otherwise adjusts [preferred] via [ensureMinContrast].
     */
    fun bestOnColor(
        container: Color,
        preferred: Color,
        alternate: Color? = null,
        minRatio: Double = WCAG_AA_TEXT,
    ): Color {
        val bg = container.copy(alpha = 1f)
        val pref = preferred.copy(alpha = 1f)
        if (contrastRatio(pref, bg) >= minRatio) return pref
        if (alternate != null) {
            val alt = alternate.copy(alpha = 1f)
            if (contrastRatio(alt, bg) >= minRatio) return alt
        }
        return ensureMinContrast(pref, bg, minRatio)
    }

    private fun lerpSrgb(fg: Color, target: Color, t: Float): Color {
        val f = t.coerceIn(0f, 1f)
        return Color(
            red = fg.red + (target.red - fg.red) * f,
            green = fg.green + (target.green - fg.green) * f,
            blue = fg.blue + (target.blue - fg.blue) * f,
            alpha = 1f,
        )
    }

    private fun searchToward(fg: Color, target: Color, bg: Color, minRatio: Double): Color? {
        if (contrastRatio(target, bg) < minRatio) return null
        var lo = 0f
        var hi = 1f
        repeat(16) {
            val mid = (lo + hi) * 0.5f
            val c = lerpSrgb(fg, target, mid)
            if (contrastRatio(c, bg) >= minRatio) hi = mid else lo = mid
        }
        return lerpSrgb(fg, target, hi)
    }

    private fun searchTowardAll(fg: Color, target: Color, bgs: List<Color>, minRatio: Double): Color? {
        if (bgs.any { contrastRatio(target, it) < minRatio }) return null
        var lo = 0f
        var hi = 1f
        repeat(16) {
            val mid = (lo + hi) * 0.5f
            val c = lerpSrgb(fg, target, mid)
            if (bgs.all { contrastRatio(c, it) >= minRatio }) hi = mid else lo = mid
        }
        return lerpSrgb(fg, target, hi)
    }
}
