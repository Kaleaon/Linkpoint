package app.linkpoint.viewer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.audio.SoundRadarBlip
import app.linkpoint.viewer.audio.SoundRadarBlipKind
import app.linkpoint.viewer.audio.SoundRadarMode
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

internal const val SOUND_RADAR_OVERLAY_TEST_TAG = "world_sound_radar_overlay"
internal const val SOUND_RADAR_CANVAS_TEST_TAG = "world_sound_radar_canvas"

/** Elevation threshold (`30°` in radians) above which vertical offset chevrons are rendered. */
internal const val SOUND_RADAR_ELEVATION_THRESHOLD_RAD: Float = (PI / 6.0).toFloat()

/**
 * Pure-layout calculation of the peripheral radar ring diameter inside the HUD-cleared safe box.
 * Ensures the ring never collides with top/bottom HUD chrome, safe insets, or side drawers.
 */
internal fun computeSoundRadarDiameterDp(
    availableWidth: Dp,
    availableHeight: Dp,
): Dp {
    val limiting = minOf(availableWidth, availableHeight)
    val maxAllowed = (limiting - 16.dp).coerceAtLeast(0.dp)
    if (maxAllowed <= 0.dp) return 0.dp
    val target = limiting * 0.68f
    return target.coerceIn(112.dp, 288.dp).coerceAtMost(maxAllowed)
}

/**
 * Converts listener-relative [azimuthRad] (`0` = front, `+PI/2` = right, `-PI/2` = left, `±PI` = back)
 * into Compose `Canvas.drawArc` degrees (`-90°` = 12 o'clock / top, `0°` = 3 o'clock / right).
 */
internal fun soundRadarAzimuthToCanvasDeg(azimuthRad: Float): Float = Math.toDegrees(azimuthRad.toDouble()).toFloat() - 90f

/**
 * Lightweight, strictly touch-passthrough peripheral 3D HUD sound and voice radar ring.
 *
 * Collects [blipsFlow] locally so 10 Hz sound/voice ticks only redraw the Canvas without
 * recomposing the surrounding 3D world HUD.
 */
@Composable
internal fun SoundRadarOverlay(
    blipsFlow: StateFlow<List<SoundRadarBlip>>,
    visible: Boolean,
    hudTopClearance: Dp,
    hudBottomClearance: Dp,
    modifier: Modifier = Modifier,
    extraHudPadH: Dp = 0.dp,
    extraHudPadTop: Dp = 0.dp,
    extraHudPadBottom: Dp = 0.dp,
    trailingDrawerClearance: Dp = 0.dp,
) {
    if (!visible) return
    val blips by blipsFlow.collectAsState()
    SoundRadarOverlayContent(
        blips = blips,
        hudTopClearance = hudTopClearance,
        hudBottomClearance = hudBottomClearance,
        extraHudPadH = extraHudPadH,
        extraHudPadTop = extraHudPadTop,
        extraHudPadBottom = extraHudPadBottom,
        trailingDrawerClearance = trailingDrawerClearance,
        modifier = modifier,
    )
}

@Composable
internal fun SoundRadarOverlayContent(
    blips: List<SoundRadarBlip>,
    hudTopClearance: Dp,
    hudBottomClearance: Dp,
    modifier: Modifier = Modifier,
    extraHudPadH: Dp = 0.dp,
    extraHudPadTop: Dp = 0.dp,
    extraHudPadBottom: Dp = 0.dp,
    trailingDrawerClearance: Dp = 0.dp,
) {
    val lp = LocalLinkpoint.current
    val cs = MaterialTheme.colorScheme
    val voiceBlipColor = lp.info
    val avatarSoundBlipColor = lp.warn
    val objectSoundBlipColor = lp.ok
    val ringGuideColor = cs.onSurface
    BoxWithConstraints(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .fillMaxSize()
            .padding(
                start = 8.dp + extraHudPadH,
                end = 8.dp + extraHudPadH + trailingDrawerClearance,
                top = hudTopClearance + extraHudPadTop,
                bottom = hudBottomClearance + extraHudPadBottom,
            )
            .testTag(SOUND_RADAR_OVERLAY_TEST_TAG),
    ) {
        val ringDiameter = computeSoundRadarDiameterDp(
            availableWidth = maxWidth,
            availableHeight = maxHeight,
        )
        if (ringDiameter <= 0.dp) return@BoxWithConstraints

        Canvas(
            modifier = Modifier
                .size(ringDiameter)
                .testTag(SOUND_RADAR_CANVAS_TEST_TAG),
        ) {
            drawSoundRadarRing(
                blips = blips,
                voiceBlipColor = voiceBlipColor,
                avatarSoundBlipColor = avatarSoundBlipColor,
                objectSoundBlipColor = objectSoundBlipColor,
                ringGuideColor = ringGuideColor,
            )
        }
    }
}

private fun DrawScope.drawSoundRadarRing(
    blips: List<SoundRadarBlip>,
    voiceBlipColor: Color,
    avatarSoundBlipColor: Color,
    objectSoundBlipColor: Color,
    ringGuideColor: Color,
) {
    val center = Offset(size.width * 0.5f, size.height * 0.5f)
    val paddingPx = 14.dp.toPx()
    val radius = (minOf(size.width, size.height) * 0.5f - paddingPx).coerceAtLeast(16f)
    val arcTopLeft = Offset(center.x - radius, center.y - radius)
    val arcSize = Size(radius * 2f, radius * 2f)

    // Subtle peripheral guide ring + cardinal ticks (top tick slightly stronger for front azimuth 0)
    val guideAlpha = if (blips.isEmpty()) 0.14f else 0.22f
    drawCircle(
        color = ringGuideColor.copy(alpha = guideAlpha),
        radius = radius,
        center = center,
        style = Stroke(width = 1.25.dp.toPx()),
    )

    val cardinalAnglesDeg = floatArrayOf(-90f, 0f, 90f, 180f)
    for (deg in cardinalAnglesDeg) {
        val isFront = deg == -90f
        val rad = Math.toRadians(deg.toDouble())
        val tickInner = radius - (if (isFront) 4.dp.toPx() else 2.5.dp.toPx())
        val tickOuter = radius + (if (isFront) 4.dp.toPx() else 2.5.dp.toPx())
        drawLine(
            color = ringGuideColor.copy(alpha = if (isFront) 0.45f else 0.22f),
            start = Offset(
                x = center.x + (cos(rad) * tickInner).toFloat(),
                y = center.y + (sin(rad) * tickInner).toFloat(),
            ),
            end = Offset(
                x = center.x + (cos(rad) * tickOuter).toFloat(),
                y = center.y + (sin(rad) * tickOuter).toFloat(),
            ),
            strokeWidth = if (isFront) 2.dp.toPx() else 1.25.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }

    for (blip in blips) {
        val visual = sqrt(blip.intensity.coerceIn(0f, 1f)).coerceIn(0.22f, 1f)
        val centerDeg = soundRadarAzimuthToCanvasDeg(blip.azimuthRad)
        val baseColor = when (blip.kind) {
            SoundRadarBlipKind.VOICE -> voiceBlipColor
            SoundRadarBlipKind.AVATAR_SOUND -> avatarSoundBlipColor
            SoundRadarBlipKind.OBJECT_SOUND -> objectSoundBlipColor
        }
        val sweepDeg = when (blip.kind) {
            SoundRadarBlipKind.VOICE -> 22f + visual * 24f
            SoundRadarBlipKind.AVATAR_SOUND -> 18f + visual * 20f
            SoundRadarBlipKind.OBJECT_SOUND -> 14f + visual * 18f
        }
        val strokePx = when (blip.kind) {
            SoundRadarBlipKind.VOICE -> (3.5f + visual * 2.5f).dp.toPx()
            SoundRadarBlipKind.AVATAR_SOUND -> (2.8f + visual * 2.0f).dp.toPx()
            SoundRadarBlipKind.OBJECT_SOUND -> (2.2f + visual * 1.8f).dp.toPx()
        }
        val alpha = (0.35f + visual * 0.60f).coerceIn(0.25f, 0.95f)
        val startDeg = centerDeg - sweepDeg * 0.5f

        // Soft outer halo for legibility over bright or dark 3D scenes
        drawArc(
            color = baseColor.copy(alpha = alpha * 0.28f),
            startAngle = startDeg - 2f,
            sweepAngle = sweepDeg + 4f,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = Stroke(width = strokePx + 5.dp.toPx(), cap = StrokeCap.Round),
        )

        // Primary directional arc
        drawArc(
            color = baseColor.copy(alpha = alpha),
            startAngle = startDeg,
            sweepAngle = sweepDeg,
            useCenter = false,
            topLeft = arcTopLeft,
            size = arcSize,
            style = Stroke(width = strokePx, cap = StrokeCap.Round),
        )

        val midRad = Math.toRadians(centerDeg.toDouble())
        val dirX = cos(midRad).toFloat()
        val dirY = sin(midRad).toFloat()
        val midPoint = Offset(center.x + dirX * radius, center.y + dirY * radius)

        // Distinct shape accent at arc midpoint for colorblind accessibility
        when (blip.kind) {
            SoundRadarBlipKind.VOICE -> {
                drawCircle(
                    color = ringGuideColor.copy(alpha = alpha),
                    radius = 3.2.dp.toPx(),
                    center = midPoint,
                )
            }

            SoundRadarBlipKind.AVATAR_SOUND -> {
                val r = 3.5.dp.toPx()
                val diamond = Path().apply {
                    moveTo(midPoint.x, midPoint.y - r)
                    lineTo(midPoint.x + r, midPoint.y)
                    lineTo(midPoint.x, midPoint.y + r)
                    lineTo(midPoint.x - r, midPoint.y)
                    close()
                }
                drawPath(path = diamond, color = baseColor.copy(alpha = alpha))
            }

            SoundRadarBlipKind.OBJECT_SOUND -> Unit
        }

        // Subtle elevation chevron when vertical offset exceeds 30 degrees
        if (abs(blip.elevationRad) > SOUND_RADAR_ELEVATION_THRESHOLD_RAD) {
            val isAbove = blip.elevationRad > 0f
            val radialOffset = if (isAbove) radius + 8.5.dp.toPx() else radius - 8.5.dp.toPx()
            val chevronCenter = Offset(center.x + dirX * radialOffset, center.y + dirY * radialOffset)
            val halfSpan = 3.5.dp.toPx()
            val tipDelta = if (isAbove) -3.dp.toPx() else 3.dp.toPx()
            val chevron = Path().apply {
                moveTo(chevronCenter.x - halfSpan, chevronCenter.y)
                lineTo(chevronCenter.x, chevronCenter.y + tipDelta)
                lineTo(chevronCenter.x + halfSpan, chevronCenter.y)
            }
            drawPath(
                path = chevron,
                color = baseColor.copy(alpha = alpha),
                style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}

/** Shared mode selector chips for [SoundRadarMode] used in Quick Prefs and Sound settings. */
@Composable
internal fun SoundRadarModeSelector(
    selectedMode: SoundRadarMode,
    onSelectMode: (SoundRadarMode) -> Unit,
    tagPrefix: String,
    showSummary: Boolean,
    modifier: Modifier = Modifier,
) {
    val density = LocalLinkpointLook.current.densityTokens
    Column(
        verticalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
        modifier = modifier.fillMaxWidth(),
    ) {
        Text(
            text = stringResource(R.string.world_quick_prefs_audio_radar_title),
            style = if (showSummary) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelLarge,
            color = if (showSummary) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (showSummary) {
            Text(
                text = stringResource(R.string.world_quick_prefs_audio_radar_summary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        ThemedFlowActionRow(horizontalSpacing = if (showSummary) density.listSpacing else density.listSpacing / 2) {
            val radarModes = listOf(
                Triple(SoundRadarMode.OFF, R.string.world_quick_prefs_audio_radar_off, "off"),
                Triple(SoundRadarMode.AUTO_WHEN_MUTED, R.string.world_quick_prefs_audio_radar_auto, "auto"),
                Triple(SoundRadarMode.ALWAYS_ON, R.string.world_quick_prefs_audio_radar_always, "always"),
            )
            for ((mode, labelRes, tagSuffix) in radarModes) {
                ThemedChip(
                    selected = selectedMode == mode,
                    onClick = { onSelectMode(mode) },
                    label = { Text(stringResource(labelRes)) },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("${tagPrefix}_$tagSuffix"),
                )
            }
        }
    }
}
