package app.linkpoint.viewer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.world.shared.ProjectedWorldLabel
import app.linkpoint.viewer.world.shared.ProjectedWorldLabelKind
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Non-interactive 2D Compose [Canvas] overlay that renders projected in-world object hover text
 * (`llSetText` with decoded RGBA color) and nearby avatar nameplates (with distance) above
 * `WorldSurfaceView` and strictly beneath the RLVa vision-sphere scrim, center reticle, and HUD.
 *
 * Isolates [labelsFlow] collection inside this leaf composable so camera movement never triggers
 * recomposition of `WorldScreen`, intercepts zero pointer events, and adds zero TalkBack nodes
 * (preventing duplication with `WorldSurfaceView`'s virtual accessibility tree).
 */
@Composable
fun ProjectedWorldLabelOverlay(
    labelsFlow: StateFlow<List<ProjectedWorldLabel>>,
    visible: Boolean,
    allowAvatarNames: Boolean,
    modifier: Modifier = Modifier,
    safeDrawingInsets: WindowInsets = WindowInsets.safeDrawing,
) {
    if (!visible) return

    val labelsState = labelsFlow.collectAsState()

    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val typography = MaterialTheme.typography
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val safeLeftPx = safeDrawingInsets.getLeft(density, layoutDirection).toFloat()
    val safeTopPx = safeDrawingInsets.getTop(density).toFloat()
    val safeRightPx = safeDrawingInsets.getRight(density, layoutDirection).toFloat()
    val safeBottomPx = safeDrawingInsets.getBottom(density).toFloat()
    val textMeasurer = rememberTextMeasurer(cacheSize = PROJECTED_LABEL_TEXT_CACHE_SIZE)

    val nameplateTitleStyle = remember(typography) {
        typography.labelLarge.copy(
            fontSize = 13.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
    }
    val nameplateSubStyle = remember(typography) {
        typography.labelSmall.copy(
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
    }
    val hoverTextStyle = remember(typography) {
        typography.labelMedium.copy(
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
    }

    val nameplateFill = remember(cs) { cs.surfaceContainer.copy(alpha = NAMEPLATE_PILL_ALPHA) }
    val hoverFill = remember(cs) { cs.surfaceContainer.copy(alpha = HOVER_TEXT_PILL_ALPHA) }
    val pillBorderColor = remember(lp) { lp.trackOutline.copy(alpha = 0.90f) }
    val nameplateTextColor = remember(cs.onSurface, nameplateFill) {
        resolveNameplateTextColor(cs.onSurface, nameplateFill)
    }
    val nameplateDistanceColor = remember(cs.onSurfaceVariant, nameplateFill) {
        resolveNameplateTextColor(cs.onSurfaceVariant, nameplateFill)
    }
    val hoverColorCache = remember(hoverFill) { HoverTextColorCache(hoverFill) }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .testTag("world_projected_label_overlay"),
    ) {
        val labels = labelsState.value
        if (labels.isEmpty() || size.width <= 1f || size.height <= 1f) return@Canvas
        val padH = 12.dp.toPx()
        val padV = 6.dp.toPx()
        val lineGap = 1.dp.toPx()
        val borderWidth = 1.dp.toPx()
        val edgeInset = 8.dp.toPx()
        val minLeftBound = safeLeftPx + edgeInset
        val minTopBound = safeTopPx + edgeInset
        val safeWidth = (size.width - safeLeftPx - safeRightPx - edgeInset * 2f).coerceAtLeast(48f)
        val maxPillWidthPx = minOf(260.dp.toPx(), safeWidth).coerceAtLeast(48f)
        val maxTextWidthPx = (maxPillWidthPx - padH * 2f).roundToInt().coerceAtLeast(16)
        val maxHoverCornerPx = 16.dp.toPx()

        // Draw far-to-near so closer labels remain cleanly readable on top of farther ones.
        for (i in labels.lastIndex downTo 0) {
            val label = labels[i]
            if (label.kind == ProjectedWorldLabelKind.AVATAR_NAMEPLATE && !allowAvatarNames) continue

            if (label.kind == ProjectedWorldLabelKind.AVATAR_NAMEPLATE) {
                val titleLayout = textMeasurer.measure(
                    text = AnnotatedString(label.text),
                    style = nameplateTitleStyle,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 1,
                    constraints = Constraints(maxWidth = maxTextWidthPx),
                )
                val distText = label.secondaryText
                val subLayout = if (!distText.isNullOrEmpty()) {
                    textMeasurer.measure(
                        text = AnnotatedString(distText),
                        style = nameplateSubStyle,
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 1,
                        constraints = Constraints(maxWidth = maxTextWidthPx),
                    )
                } else {
                    null
                }
                val contentW = maxOf(titleLayout.size.width, subLayout?.size?.width ?: 0).toFloat()
                val contentH = titleLayout.size.height.toFloat() +
                    if (subLayout != null) lineGap + subLayout.size.height.toFloat() else 0f
                val pillW = contentW + padH * 2f
                val pillH = contentH + padV * 2f
                val left = (label.screenX - pillW * 0.5f)
                    .coerceIn(minLeftBound, (size.width - safeRightPx - edgeInset - pillW).coerceAtLeast(minLeftBound))
                val top = (label.screenY - pillH)
                    .coerceIn(minTopBound, (size.height - safeBottomPx - edgeInset - pillH).coerceAtLeast(minTopBound))
                val corner = CornerRadius(pillH * 0.5f, pillH * 0.5f)

                drawRoundRect(
                    color = nameplateFill,
                    topLeft = Offset(left, top),
                    size = Size(pillW, pillH),
                    cornerRadius = corner,
                )
                drawRoundRect(
                    color = pillBorderColor,
                    topLeft = Offset(left, top),
                    size = Size(pillW, pillH),
                    cornerRadius = corner,
                    style = Stroke(width = borderWidth),
                )
                drawText(
                    textLayoutResult = titleLayout,
                    color = nameplateTextColor,
                    topLeft = Offset(
                        x = left + (pillW - titleLayout.size.width) * 0.5f,
                        y = top + padV,
                    ),
                )
                if (subLayout != null) {
                    drawText(
                        textLayoutResult = subLayout,
                        color = nameplateDistanceColor,
                        topLeft = Offset(
                            x = left + (pillW - subLayout.size.width) * 0.5f,
                            y = top + padV + titleLayout.size.height + lineGap,
                        ),
                    )
                }
            } else {
                val alphaByte = (label.textColorArgb ushr 24) and 0xFF
                if (alphaByte == 0) continue
                val textColor = hoverColorCache.resolve(label.textColorArgb)
                val hoverLayout = textMeasurer.measure(
                    text = AnnotatedString(label.text),
                    style = hoverTextStyle,
                    overflow = TextOverflow.Ellipsis,
                    maxLines = 6,
                    constraints = Constraints(maxWidth = maxTextWidthPx),
                )
                val pillW = hoverLayout.size.width.toFloat() + padH * 2f
                val pillH = hoverLayout.size.height.toFloat() + padV * 2f
                val left = (label.screenX - pillW * 0.5f)
                    .coerceIn(minLeftBound, (size.width - safeRightPx - edgeInset - pillW).coerceAtLeast(minLeftBound))
                val top = (label.screenY - pillH)
                    .coerceIn(minTopBound, (size.height - safeBottomPx - edgeInset - pillH).coerceAtLeast(minTopBound))
                val radius = if (hoverLayout.lineCount <= 2) {
                    minOf(pillH * 0.5f, maxHoverCornerPx * 1.5f)
                } else {
                    maxHoverCornerPx
                }
                val corner = CornerRadius(radius, radius)

                drawRoundRect(
                    color = hoverFill,
                    topLeft = Offset(left, top),
                    size = Size(pillW, pillH),
                    cornerRadius = corner,
                )
                drawRoundRect(
                    color = pillBorderColor,
                    topLeft = Offset(left, top),
                    size = Size(pillW, pillH),
                    cornerRadius = corner,
                    style = Stroke(width = borderWidth),
                )
                drawText(
                    textLayoutResult = hoverLayout,
                    color = textColor,
                    topLeft = Offset(
                        x = left + (pillW - hoverLayout.size.width) * 0.5f,
                        y = top + padV,
                    ),
                )
            }
        }
    }
}

internal const val HOVER_TEXT_PILL_ALPHA: Float = 0.82f
internal const val NAMEPLATE_PILL_ALPHA: Float = 0.86f
internal const val PROJECTED_LABEL_TEXT_CACHE_SIZE: Int = 128
internal const val HOVER_TEXT_COLOR_CACHE_MAX_ENTRIES: Int = 128

/**
 * Bounded LRU cache mapping raw LSL/HUD hover text ARGB ints to WCAG AA contrast-resolved
 * Compose [Color] values for a fixed [pillFill].
 *
 * Keyed per `hoverFill` via `remember(hoverFill)` so theme or palette switches immediately start
 * with a fresh cache, while animated `llSetText` scripts cycling through many colors stay bounded
 * to [maxEntries] entries.
 */
internal class HoverTextColorCache(
    private val pillFill: Color,
    private val maxEntries: Int = HOVER_TEXT_COLOR_CACHE_MAX_ENTRIES,
    private val resolver: (Int, Color) -> Color = ::resolveHoverTextColor,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive, got $maxEntries" }
    }

    private val entries = object : LinkedHashMap<Int, Color>(
        minOf(maxEntries, 32),
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Color>?): Boolean = size > maxEntries
    }

    val size: Int
        get() = entries.size

    fun resolve(textColorArgb: Int): Color {
        val alphaByte = (textColorArgb ushr 24) and 0xFF
        if (alphaByte == 0) return Color.Transparent
        entries[textColorArgb]?.let { return it }
        val resolved = resolver(textColorArgb, pillFill)
        entries[textColorArgb] = resolved
        return resolved
    }
}

/**
 * Resolves an avatar nameplate text color so it achieves at least [ColorContrast.WCAG_AA_TEXT]
 * (4.5:1) contrast against [pillFill] under worst-case pure-black and pure-white 3D scene
 * bleed-through.
 */
internal fun resolveNameplateTextColor(
    rawColor: Color,
    pillFill: Color,
): Color {
    val darkBackdrop = Color(red = 0f, green = 0f, blue = 0f, alpha = 1f)
    val brightBackdrop = Color(red = 1f, green = 1f, blue = 1f, alpha = 1f)
    val bgOverBlack = compositeOverOpaque(pillFill, darkBackdrop)
    val bgOverWhite = compositeOverOpaque(pillFill, brightBackdrop)
    return ColorContrast.ensureMinContrastAgainstBoth(
        fg = rawColor,
        bg1 = bgOverBlack,
        bg2 = bgOverWhite,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
}

/**
 * Resolves an LSL/HUD hover text ARGB color so that it achieves at least
 * [ColorContrast.WCAG_AA_TEXT] (4.5:1) contrast against [pillFill] even under
 * worst-case 3D scene bleed-through (pure black or pure white behind the pill),
 * preserving the original hue and translucency whenever legible.
 *
 * Zero-alpha inputs remain [Color.Transparent] so scripts that hide hover text
 * via `alpha == 0` stay hidden.
 */
internal fun resolveHoverTextColor(
    textColorArgb: Int,
    pillFill: Color,
): Color {
    val alphaByte = (textColorArgb ushr 24) and 0xFF
    if (alphaByte == 0) return Color.Transparent

    val raw = Color(textColorArgb)
    val darkBackdrop = Color(red = 0f, green = 0f, blue = 0f, alpha = 1f)
    val brightBackdrop = Color(red = 1f, green = 1f, blue = 1f, alpha = 1f)
    val bgOverBlack = compositeOverOpaque(pillFill, darkBackdrop)
    val bgOverWhite = compositeOverOpaque(pillFill, brightBackdrop)

    val adjustedOpaque = ColorContrast.ensureMinContrastAgainstBoth(
        fg = raw,
        bg1 = bgOverBlack,
        bg2 = bgOverWhite,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )

    fun meetsContrastAt(alpha: Float): Boolean {
        val overBlack = compositeOverOpaque(adjustedOpaque, bgOverBlack, alpha)
        val overWhite = compositeOverOpaque(adjustedOpaque, bgOverWhite, alpha)
        return ColorContrast.contrastRatio(overBlack, bgOverBlack) >= ColorContrast.WCAG_AA_TEXT &&
            ColorContrast.contrastRatio(overWhite, bgOverWhite) >= ColorContrast.WCAG_AA_TEXT
    }

    val rawAlpha = raw.alpha.coerceIn(0f, 1f)
    if (meetsContrastAt(rawAlpha)) {
        return adjustedOpaque.copy(alpha = rawAlpha)
    }
    if (!meetsContrastAt(1f)) {
        return adjustedOpaque.copy(alpha = 1f)
    }

    var lo = rawAlpha
    var hi = 1f
    repeat(16) {
        val mid = (lo + hi) * 0.5f
        if (meetsContrastAt(mid)) hi = mid else lo = mid
    }
    val quantizedAlpha = (ceil(hi * 255f) / 255f).coerceIn(rawAlpha, 1f)
    return adjustedOpaque.copy(alpha = quantizedAlpha)
}

private fun compositeOverOpaque(
    fg: Color,
    bg: Color,
    alpha: Float = fg.alpha,
): Color {
    val a = alpha.coerceIn(0f, 1f)
    val inv = 1f - a
    return Color(
        red = fg.red * a + bg.red * inv,
        green = fg.green * a + bg.green * inv,
        blue = fg.blue * a + bg.blue * inv,
        alpha = 1f,
    )
}
