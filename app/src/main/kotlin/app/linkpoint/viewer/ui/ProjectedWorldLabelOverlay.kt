package app.linkpoint.viewer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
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
) {
    if (!visible) return

    val labels by labelsFlow.collectAsState()
    if (labels.isEmpty()) return

    val cs = MaterialTheme.colorScheme
    val textMeasurer = rememberTextMeasurer(cacheSize = 64)

    val nameplateTitleStyle = MaterialTheme.typography.labelLarge.copy(
        fontSize = 13.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
    )
    val nameplateSubStyle = MaterialTheme.typography.labelSmall.copy(
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
    )
    val hoverTextStyle = MaterialTheme.typography.labelMedium.copy(
        fontSize = 12.5.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
    )

    val nameplateFill = cs.surfaceContainer.copy(alpha = 0.78f)
    val hoverFill = cs.surfaceContainer.copy(alpha = HOVER_TEXT_PILL_ALPHA)
    val pillBorderColor = cs.outlineVariant.copy(alpha = 0.45f)
    val nameplateTextColor = cs.onSurface
    val nameplateDistanceColor = cs.onSurfaceVariant

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .testTag("world_projected_label_overlay"),
    ) {
        if (size.width <= 1f || size.height <= 1f) return@Canvas
        val padH = 12.dp.toPx()
        val padV = 6.dp.toPx()
        val lineGap = 1.dp.toPx()
        val borderWidth = 1.dp.toPx()
        val edgeInset = 8.dp.toPx()
        val maxPillWidthPx = minOf(260.dp.toPx(), size.width - edgeInset * 2f).coerceAtLeast(48f)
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
                    .coerceIn(edgeInset, (size.width - edgeInset - pillW).coerceAtLeast(edgeInset))
                val top = (label.screenY - pillH)
                    .coerceIn(edgeInset, (size.height - edgeInset - pillH).coerceAtLeast(edgeInset))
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
                val textColor = resolveHoverTextColor(label.textColorArgb, hoverFill)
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
                    .coerceIn(edgeInset, (size.width - edgeInset - pillW).coerceAtLeast(edgeInset))
                val top = (label.screenY - pillH)
                    .coerceIn(edgeInset, (size.height - edgeInset - pillH).coerceAtLeast(edgeInset))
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
