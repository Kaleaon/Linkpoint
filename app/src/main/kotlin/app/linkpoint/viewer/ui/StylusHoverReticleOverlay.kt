package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LinkpointColors
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import kotlin.math.roundToInt

/** Live stylus hover cursor state rendered above `ProjectedWorldLabelOverlay` on `WorldScreen`. */
internal data class StylusHoverState(
    val xPx: Float,
    val yPx: Float,
    val targetLabel: String? = null,
    val isHudTarget: Boolean = false,
)

/**
 * Resolves the contrasting halo stroke color for [StylusHoverReticleOverlay] so the dual-ring
 * reticle maintains >= 3.0:1 non-text contrast over both pure black and pure white 3D scenes.
 */
internal fun resolveStylusReticleHaloColor(
    reticleColor: Color,
    extra: LinkpointColors,
    colorScheme: ColorScheme,
): Color = ColorContrast.bestOnColor(
    container = reticleColor,
    preferred = extra.reticleHalo,
    alternate = colorScheme.onSurface,
    minRatio = ColorContrast.WCAG_AA_CHROME,
)

/**
 * Lightweight stylus hover reticle and compact target label chip layered above
 * `ProjectedWorldLabelOverlay` in `WorldScreen`.
 */
@Composable
internal fun StylusHoverReticleOverlay(
    hoverState: StylusHoverState?,
    visible: Boolean,
    modifier: Modifier = Modifier,
    safeDrawingInsets: WindowInsets = WindowInsets.safeDrawing,
) {
    if (!visible || hoverState == null) return

    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val look = LocalLinkpointLook.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val safeLeftPx = safeDrawingInsets.getLeft(density, layoutDirection).toFloat()
    val safeTopPx = safeDrawingInsets.getTop(density).toFloat()
    val safeRightPx = safeDrawingInsets.getRight(density, layoutDirection).toFloat()
    val safeBottomPx = safeDrawingInsets.getBottom(density).toFloat()
    val reticleColor = if (hoverState.isHudTarget) cs.tertiary else cs.primary
    val haloColor = resolveStylusReticleHaloColor(reticleColor, lp, cs)
    val ringRadiusPx = with(density) { 12.dp.toPx() }
    val innerDotRadiusPx = with(density) { 2.5.dp.toPx() }
    val dotHaloPadPx = with(density) { 1.25.dp.toPx() }
    val tickInnerPx = with(density) { 15.dp.toPx() }
    val tickOuterPx = with(density) { 20.dp.toPx() }
    val strokeWidthPx = with(density) { 1.75.dp.toPx() }
    val haloStrokeWidthPx = strokeWidthPx + with(density) { 2.dp.toPx() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("stylus_hover_reticle"),
    ) {
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val maxHeightPx = with(density) { maxHeight.toPx() }
        val cx = hoverState.xPx.coerceIn(0f, maxWidthPx)
        val cy = hoverState.yPx.coerceIn(0f, maxHeightPx)

        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(cx, cy)
            drawCircle(
                color = reticleColor.copy(alpha = 0.24f),
                radius = ringRadiusPx,
                center = center,
            )
            // Dual-ring reticle halo + foreground ring (matching WorldCenterReticle)
            drawCircle(
                color = haloColor,
                radius = ringRadiusPx,
                center = center,
                style = Stroke(width = haloStrokeWidthPx),
            )
            drawCircle(
                color = reticleColor,
                radius = ringRadiusPx,
                center = center,
                style = Stroke(width = strokeWidthPx),
            )
            drawCircle(
                color = haloColor,
                radius = innerDotRadiusPx + dotHaloPadPx,
                center = center,
            )
            drawCircle(
                color = reticleColor,
                radius = innerDotRadiusPx,
                center = center,
            )
            val tickSegments = arrayOf(
                Offset(cx - tickOuterPx, cy) to Offset(cx - tickInnerPx, cy),
                Offset(cx + tickInnerPx, cy) to Offset(cx + tickOuterPx, cy),
                Offset(cx, cy - tickOuterPx) to Offset(cx, cy - tickInnerPx),
                Offset(cx, cy + tickInnerPx) to Offset(cx, cy + tickOuterPx),
            )
            for ((start, end) in tickSegments) {
                drawLine(color = haloColor, start = start, end = end, strokeWidth = haloStrokeWidthPx)
                drawLine(color = reticleColor, start = start, end = end, strokeWidth = strokeWidthPx)
            }
        }

        val label = hoverState.targetLabel?.takeIf { it.isNotBlank() }
        if (label != null) {
            val horizontalOffsetPx = with(density) { 18.dp.toPx() }
            val verticalOffsetPx = with(density) { 36.dp.toPx() }
            val marginPx = with(density) { 8.dp.toPx() }
            val safeWidthPx = (maxWidthPx - safeLeftPx - safeRightPx - marginPx * 2f).coerceAtLeast(0f)
            val safeWidthDp = with(density) { safeWidthPx.toDp() }
            val maxChipWidthDp = minOf(200.dp, safeWidthDp)
            val minChipX = safeLeftPx + marginPx
            val minChipY = safeTopPx + marginPx
            val maxRightEdgePx = maxWidthPx - safeRightPx - marginPx
            val maxBottomEdgePx = maxHeightPx - safeBottomPx - marginPx

            Surface(
                shape = look.chipShape,
                color = cs.surfaceContainerHigh.copy(alpha = 0.94f),
                contentColor = cs.onSurface,
                border = BorderStroke(1.dp, reticleColor.copy(alpha = 0.85f)),
                shadowElevation = 4.dp,
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        val chipW = placeable.width.toFloat()
                        val chipH = placeable.height.toFloat()
                        val maxChipX = (maxRightEdgePx - chipW).coerceAtLeast(minChipX)
                        val maxChipY = (maxBottomEdgePx - chipH).coerceAtLeast(minChipY)
                        val chipX = if (cx + horizontalOffsetPx + chipW > maxRightEdgePx) {
                            (cx - horizontalOffsetPx - chipW).coerceIn(minChipX, maxChipX)
                        } else {
                            (cx + horizontalOffsetPx).coerceIn(minChipX, maxChipX)
                        }
                        val chipY = if (cy - verticalOffsetPx < minChipY) {
                            (cy + horizontalOffsetPx).coerceIn(minChipY, maxChipY)
                        } else {
                            (cy - verticalOffsetPx).coerceIn(minChipY, maxChipY)
                        }
                        layout(placeable.width, placeable.height) {
                            placeable.place(chipX.roundToInt(), chipY.roundToInt())
                        }
                    }
                    .widthIn(max = maxChipWidthDp)
                    // Transient hover label: keep it out of the TalkBack tree
                    // while preserving the testTag for UI layout tests.
                    .clearAndSetSemantics {
                        testTag = "stylus_hover_label"
                    },
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Medium,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}
