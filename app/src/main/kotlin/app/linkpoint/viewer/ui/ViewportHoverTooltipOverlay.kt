package app.linkpoint.viewer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.viewer.world.ViewportHoverTarget
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

/**
 * Lightweight, non-interactive 2D Compose overlay rendering a transient tooltip near the
 * physical mouse cursor when hovering over an in-world object, avatar, or worn HUD prim.
 *
 * Isolates [hoveredTargetFlow] collection inside this leaf composable so mouse hover updates
 * never trigger recomposition of `WorldScreen`, intercept zero pointer events, and add zero
 * TalkBack nodes.
 */
@Composable
fun ViewportHoverTooltipOverlay(
    hoveredTargetFlow: StateFlow<ViewportHoverTarget?>,
    visible: Boolean,
    modifier: Modifier = Modifier,
    safeDrawingInsets: WindowInsets = WindowInsets.safeDrawing,
) {
    if (!visible) return

    val target by hoveredTargetFlow.collectAsState()
    val label = target?.label?.takeIf { it.isNotBlank() } ?: return
    val cursorX = target?.screenX ?: return
    val cursorY = target?.screenY ?: return

    val cs = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val safeLeftPx = safeDrawingInsets.getLeft(density, layoutDirection).toFloat()
    val safeTopPx = safeDrawingInsets.getTop(density).toFloat()
    val safeRightPx = safeDrawingInsets.getRight(density, layoutDirection).toFloat()
    val safeBottomPx = safeDrawingInsets.getBottom(density).toFloat()
    val textMeasurer = rememberTextMeasurer(cacheSize = 16)
    val textStyle = MaterialTheme.typography.labelMedium.copy(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        color = cs.onSurface,
    )
    val fillColor = cs.surfaceContainerHigh.copy(alpha = 0.92f)
    val borderColor = cs.outlineVariant.copy(alpha = 0.65f)

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .testTag("world_mouse_hover_tooltip"),
    ) {
        if (size.width <= 1f || size.height <= 1f) return@Canvas
        val padH = 10.dp.toPx()
        val padV = 5.dp.toPx()
        val edgeInset = 8.dp.toPx()
        val minLeftBound = safeLeftPx + edgeInset
        val minTopBound = safeTopPx + edgeInset
        val cursorOffsetX = 14.dp.toPx()
        val cursorOffsetY = 18.dp.toPx()
        val cornerRadius = 8.dp.toPx()
        val borderWidth = 1.dp.toPx()
        val safeWidth = (size.width - safeLeftPx - safeRightPx - edgeInset * 2f).coerceAtLeast(48f)
        val maxPillWidth = minOf(240.dp.toPx(), safeWidth).coerceAtLeast(48f)
        val maxTextWidth = (maxPillWidth - padH * 2f).roundToInt().coerceAtLeast(16)

        val textLayout = textMeasurer.measure(
            text = AnnotatedString(label),
            style = textStyle,
            overflow = TextOverflow.Ellipsis,
            maxLines = 1,
            constraints = Constraints(maxWidth = maxTextWidth),
        )
        val pillW = textLayout.size.width.toFloat() + padH * 2f
        val pillH = textLayout.size.height.toFloat() + padV * 2f

        val rawLeft = cursorX + cursorOffsetX
        val rawTop = cursorY - pillH - cursorOffsetY
        val maxLeftBound = (size.width - safeRightPx - pillW - edgeInset).coerceAtLeast(minLeftBound)
        val maxTopBound = (size.height - safeBottomPx - pillH - edgeInset).coerceAtLeast(minTopBound)
        val left = rawLeft.coerceIn(minLeftBound, maxLeftBound)
        val top = if (rawTop < minTopBound) {
            (cursorY + cursorOffsetY).coerceIn(minTopBound, maxTopBound)
        } else {
            rawTop.coerceIn(minTopBound, maxTopBound)
        }

        val topLeft = Offset(left, top)
        val pillSize = Size(pillW, pillH)
        val radius = CornerRadius(cornerRadius, cornerRadius)
        drawRoundRect(color = fillColor, topLeft = topLeft, size = pillSize, cornerRadius = radius)
        drawRoundRect(
            color = borderColor,
            topLeft = topLeft,
            size = pillSize,
            cornerRadius = radius,
            style = Stroke(width = borderWidth),
        )
        drawText(
            textLayoutResult = textLayout,
            topLeft = Offset(left + padH, top + padV),
        )
    }
}
