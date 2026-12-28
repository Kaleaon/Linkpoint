package app.linkpoint.viewer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.OpenWith
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.world.shared.GizmoAxis
import app.linkpoint.viewer.world.shared.GizmoCoordFrame
import app.linkpoint.viewer.world.shared.GizmoHandleId
import app.linkpoint.viewer.world.shared.GizmoMode
import app.linkpoint.viewer.world.shared.ProjectedAxisHandle
import app.linkpoint.viewer.world.shared.ProjectedGizmoState
import app.linkpoint.viewer.world.shared.ProjectedJointPin
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Shared screen-projected 3D gizmo overlay layered beside `ProjectedWorldLabelOverlay` and
 * `StylusHoverReticleOverlay` in `WorldScreen`.
 *
 * Renders:
 * - Build Studio X/Y/Z translate arrows, rotation arcs, and scale handles in World or Local frame,
 *   plus a compact mode/frame/snap toggle strip.
 * - Avatar Poser projected joint pins and Pitch/Yaw/Roll rotation arcs around the active joint.
 * - A live floating numeric delta badge anchored near the active pivot during drags.
 */
@Composable
internal fun ViewportGizmoOverlay(
    stateFlow: StateFlow<ProjectedGizmoState>,
    visible: Boolean,
    onModeChange: (GizmoMode) -> Unit,
    onCoordFrameToggle: () -> Unit,
    onSnapToggle: () -> Unit,
    modifier: Modifier = Modifier,
    safeDrawingInsets: WindowInsets = WindowInsets.safeDrawing,
    topHudClearance: Dp = 64.dp,
) {
    if (!visible) return
    val state by stateFlow.collectAsState()
    if (!state.active) return

    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val safeLeftPx = safeDrawingInsets.getLeft(density, layoutDirection).toFloat()
    val safeTopPx = safeDrawingInsets.getTop(density).toFloat()
    val safeRightPx = safeDrawingInsets.getRight(density, layoutDirection).toFloat()
    val safeBottomPx = safeDrawingInsets.getBottom(density).toFloat()

    val axisColorX = cs.error
    val axisColorY = lp.ok
    val axisColorZ = lp.info
    val haloColor = lp.reticleHalo
    val highlightColor = lp.warn
    val selectedPinColor = cs.secondary
    val idlePinColor = cs.onSurface

    val baseStrokePx = with(density) { 2.75.dp.toPx() }
    val activeStrokePx = with(density) { 4.25.dp.toPx() }
    val haloPadPx = with(density) { 2.5.dp.toPx() }
    val arrowHeadLenPx = with(density) { 12.dp.toPx() }
    val scaleBoxHalfPx = with(density) { 5.5.dp.toPx() }
    val pivotRadiusPx = with(density) { 5.dp.toPx() }
    val pinRadiusPx = with(density) { 7.dp.toPx() }
    val selectedPinRadiusPx = with(density) { 9.5.dp.toPx() }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .testTag("viewport_gizmo_overlay"),
    ) {
        val maxWidthPx = with(density) { maxWidth.toPx() }
        val maxHeightPx = with(density) { maxHeight.toPx() }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .testTag("viewport_gizmo_canvas"),
        ) {
            val activeAxis = (state.activeHandle as? GizmoHandleId.Axis)?.axis
            val hoveredAxis = (state.hoveredHandle as? GizmoHandleId.Axis)?.axis
            val alphaMultiplier = if (state.locked) 0.4f else 1f

            for (handle in state.handles) {
                val baseColor = when (handle.axis) {
                    GizmoAxis.X -> axisColorX
                    GizmoAxis.Y -> axisColorY
                    GizmoAxis.Z -> axisColorZ
                }
                val isActive = activeAxis == handle.axis
                val isHovered = hoveredAxis == handle.axis
                val color = (if (isActive) highlightColor else baseColor).copy(
                    alpha = (if (activeAxis != null && !isActive) 0.45f else 1f) * alphaMultiplier,
                )
                val strokePx = if (isActive || isHovered) activeStrokePx else baseStrokePx
                drawProjectedAxisHandle(
                    handle = handle,
                    mode = state.mode,
                    color = color,
                    haloColor = haloColor.copy(alpha = 0.85f * alphaMultiplier),
                    strokePx = strokePx,
                    haloPadPx = haloPadPx,
                    arrowHeadLenPx = arrowHeadLenPx,
                    scaleBoxHalfPx = scaleBoxHalfPx,
                )
            }

            if (state.isPoserMode) {
                val hoveredBone = (state.hoveredHandle as? GizmoHandleId.JointPin)?.boneName
                for (pin in state.jointPins) {
                    drawProjectedJointPin(
                        pin = pin,
                        isHovered = hoveredBone == pin.boneName,
                        selectedColor = selectedPinColor,
                        overrideColor = highlightColor,
                        idleColor = idlePinColor,
                        haloColor = haloColor,
                        pinRadiusPx = pinRadiusPx,
                        selectedPinRadiusPx = selectedPinRadiusPx,
                    )
                }
            } else {
                val pivot = Offset(state.pivotScreenX, state.pivotScreenY)
                drawCircle(
                    color = haloColor.copy(alpha = 0.9f * alphaMultiplier),
                    radius = pivotRadiusPx + haloPadPx * 0.6f,
                    center = pivot,
                )
                drawCircle(
                    color = (if (state.activeHandle != null) highlightColor else cs.onSurface)
                        .copy(alpha = alphaMultiplier),
                    radius = pivotRadiusPx,
                    center = pivot,
                )
            }
        }

        val deltaText = state.deltaLabel?.takeIf { it.isNotBlank() }
        if (deltaText != null) {
            val badgeOffsetYPx = with(density) { 44.dp.toPx() }
            val marginPx = with(density) { 12.dp.toPx() }
            val targetX = state.pivotScreenX
            val targetY = (state.pivotScreenY - badgeOffsetYPx).coerceAtLeast(safeTopPx + marginPx)
            ThemedSurface(
                role = ThemedSurfaceRole.BADGE,
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val placeable = measurable.measure(constraints)
                        val minX = (safeLeftPx + marginPx).roundToInt()
                        val maxX = (maxWidthPx - safeRightPx - marginPx - placeable.width)
                            .roundToInt()
                            .coerceAtLeast(minX)
                        val minY = (safeTopPx + marginPx).roundToInt()
                        val maxY = (maxHeightPx - safeBottomPx - marginPx - placeable.height)
                            .roundToInt()
                            .coerceAtLeast(minY)
                        val px = (targetX - placeable.width / 2f).roundToInt().coerceIn(minX, maxX)
                        val py = (targetY - placeable.height / 2f).roundToInt().coerceIn(minY, maxY)
                        layout(placeable.width, placeable.height) {
                            placeable.place(px, py)
                        }
                    }
                    .testTag("viewport_gizmo_delta_badge"),
            ) {
                Text(
                    text = deltaText,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                )
            }
        }

        if (!state.isPoserMode) {
            val densityTokens = LocalLinkpointLook.current.densityTokens
            Row(
                horizontalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .windowInsetsPadding(safeDrawingInsets)
                    .padding(top = topHudClearance, start = 12.dp, end = 12.dp)
                    .horizontalScroll(rememberScrollState())
                    .testTag("viewport_gizmo_mode_bar"),
            ) {
                ThemedHudChip(
                    label = stringResource(R.string.inventory_bulk_move),
                    icon = Icons.Filled.OpenWith,
                    selected = state.mode == GizmoMode.TRANSLATE,
                    onClick = { onModeChange(GizmoMode.TRANSLATE) },
                    modifier = Modifier.testTag("gizmo_mode_translate"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.world_build_studio_rotation),
                    icon = Icons.AutoMirrored.Filled.RotateRight,
                    selected = state.mode == GizmoMode.ROTATE,
                    onClick = { onModeChange(GizmoMode.ROTATE) },
                    modifier = Modifier.testTag("gizmo_mode_rotate"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.world_build_studio_size_section),
                    icon = Icons.Filled.Straighten,
                    selected = state.mode == GizmoMode.SCALE,
                    onClick = { onModeChange(GizmoMode.SCALE) },
                    modifier = Modifier.testTag("gizmo_mode_scale"),
                )
                ThemedHudChip(
                    label = stringResource(
                        if (state.coordFrame == GizmoCoordFrame.WORLD) {
                            R.string.world_quick_prefs_audio_world
                        } else {
                            R.string.social_chat_local
                        },
                    ),
                    icon = Icons.Filled.Public,
                    selected = state.coordFrame == GizmoCoordFrame.LOCAL,
                    onClick = onCoordFrameToggle,
                    modifier = Modifier.testTag("gizmo_frame_toggle"),
                )
                ThemedHudChip(
                    label = stringResource(R.string.upload_camera_snap),
                    icon = Icons.Filled.GridOn,
                    selected = state.snapEnabled,
                    onClick = onSnapToggle,
                    modifier = Modifier.testTag("gizmo_snap_toggle"),
                )
            }
        }
    }
}

private fun DrawScope.drawProjectedAxisHandle(
    handle: ProjectedAxisHandle,
    mode: GizmoMode,
    color: Color,
    haloColor: Color,
    strokePx: Float,
    haloPadPx: Float,
    arrowHeadLenPx: Float,
    scaleBoxHalfPx: Float,
) {
    if (handle.arcPoints.size >= 2) {
        val path = Path().apply {
            val first = handle.arcPoints.first()
            moveTo(first.first, first.second)
            for (i in 1 until handle.arcPoints.size) {
                val pt = handle.arcPoints[i]
                lineTo(pt.first, pt.second)
            }
        }
        drawPath(
            path = path,
            color = haloColor,
            style = Stroke(width = strokePx + haloPadPx, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        drawPath(
            path = path,
            color = color,
            style = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
        return
    }

    val start = Offset(handle.originX, handle.originY)
    val end = Offset(handle.tipX, handle.tipY)
    drawLine(
        color = haloColor,
        start = start,
        end = end,
        strokeWidth = strokePx + haloPadPx,
        cap = StrokeCap.Round,
    )
    drawLine(
        color = color,
        start = start,
        end = end,
        strokeWidth = strokePx,
        cap = StrokeCap.Round,
    )

    if (mode == GizmoMode.SCALE) {
        val haloSize = (scaleBoxHalfPx + haloPadPx * 0.5f) * 2f
        drawRect(
            color = haloColor,
            topLeft = Offset(end.x - haloSize * 0.5f, end.y - haloSize * 0.5f),
            size = Size(haloSize, haloSize),
        )
        drawRect(
            color = color,
            topLeft = Offset(end.x - scaleBoxHalfPx, end.y - scaleBoxHalfPx),
            size = Size(scaleBoxHalfPx * 2f, scaleBoxHalfPx * 2f),
        )
    } else {
        val angle = atan2((end.y - start.y).toDouble(), (end.x - start.x).toDouble())
        val spread = 0.45
        val left = Offset(
            x = end.x - (arrowHeadLenPx * cos(angle - spread)).toFloat(),
            y = end.y - (arrowHeadLenPx * sin(angle - spread)).toFloat(),
        )
        val right = Offset(
            x = end.x - (arrowHeadLenPx * cos(angle + spread)).toFloat(),
            y = end.y - (arrowHeadLenPx * sin(angle + spread)).toFloat(),
        )
        val headPath = Path().apply {
            moveTo(end.x, end.y)
            lineTo(left.x, left.y)
            lineTo(right.x, right.y)
            close()
        }
        drawPath(
            path = headPath,
            color = haloColor,
            style = Stroke(width = haloPadPx, join = StrokeJoin.Round),
        )
        drawPath(path = headPath, color = color)
    }
}

private fun DrawScope.drawProjectedJointPin(
    pin: ProjectedJointPin,
    isHovered: Boolean,
    selectedColor: Color,
    overrideColor: Color,
    idleColor: Color,
    haloColor: Color,
    pinRadiusPx: Float,
    selectedPinRadiusPx: Float,
) {
    val center = Offset(pin.screenX, pin.screenY)
    val radius = when {
        pin.selected -> selectedPinRadiusPx
        isHovered -> pinRadiusPx * 1.25f
        else -> pinRadiusPx
    }
    val fillColor = when {
        pin.selected -> selectedColor
        isHovered || pin.hasOverride -> overrideColor
        else -> idleColor
    }
    drawCircle(
        color = haloColor.copy(alpha = 0.9f),
        radius = radius + 2.5f,
        center = center,
    )
    drawCircle(
        color = fillColor,
        radius = radius,
        center = center,
    )
}
