package app.linkpoint.viewer.ui.crystal

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.res.stringResource
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

object LinkpointCrystalDefaults {
    const val DEFAULT_CONTENT_DESCRIPTION = "Linkpoint crystal logo"
    const val BOUNDED_DURATION_MS = 4_200

    fun shouldAnimate(animated: Boolean, animatorDurationScale: Float): Boolean = animated && !CrystalLoaderDefaults.isReducedMotion(animatorDurationScale)
}

/**
 * Native Jetpack Compose Canvas rendering of the Linkpoint crystal brand mark,
 * matching web `LinkpointLogo.jsx` and master geometry in `linkpointCrystal.js`.
 */
@Composable
fun LinkpointCrystal(
    modifier: Modifier = Modifier,
    animated: Boolean = true,
    contentDescription: String? = LinkpointCrystalDefaults.DEFAULT_CONTENT_DESCRIPTION,
) {
    val reducedMotion = rememberReducedMotionEnabled()
    // The English DEFAULT_CONTENT_DESCRIPTION stays as the pure-JVM test
    // seam; the production composable resolves the default description
    // from string resources so TalkBack speaks it in the app locale. A
    // null (decorative) or caller-supplied custom description passes
    // through unchanged.
    val localizedDefaultDescription = stringResource(R.string.shell_crystal_logo_content_description)
    val effectiveContentDescription =
        if (contentDescription == LinkpointCrystalDefaults.DEFAULT_CONTENT_DESCRIPTION) {
            localizedDefaultDescription
        } else {
            contentDescription
        }
    val shouldAnimate = animated && !reducedMotion
    val colorScheme = MaterialTheme.colorScheme

    val pri = colorScheme.primary
    val priC = colorScheme.primaryContainer
    val sec = colorScheme.secondary
    val sec2 = colorScheme.tertiary
    val surf = colorScheme.surface
    val surf2 = colorScheme.surfaceVariant
    val ink = colorScheme.onBackground
    val outv = colorScheme.outlineVariant

    // Pre-allocate brushes outside draw scope
    val face1Brush = remember(pri, priC) {
        Brush.linearGradient(
            colors = listOf(pri, priC),
            start = Offset(0f, 0f),
            end = Offset(CrystalGeometry.MASTER_CANVAS_SIZE, CrystalGeometry.MASTER_CANVAS_SIZE),
        )
    }
    val face2Brush = remember(sec2, sec) {
        Brush.linearGradient(
            colors = listOf(sec2, sec),
            start = Offset(CrystalGeometry.MASTER_CANVAS_SIZE, 0f),
            end = Offset(0f, CrystalGeometry.MASTER_CANVAS_SIZE),
        )
    }
    val face3Brush = remember(sec, surf2) {
        Brush.linearGradient(
            colors = listOf(sec, surf2),
            start = Offset(CrystalGeometry.CORE_CX, CrystalGeometry.MASTER_CANVAS_SIZE),
            end = Offset(CrystalGeometry.CORE_CX, 0f),
        )
    }
    val face4Brush = remember(pri, sec2) {
        Brush.linearGradient(
            colors = listOf(pri, sec2),
            start = Offset(0f, CrystalGeometry.MASTER_CANVAS_SIZE),
            end = Offset(CrystalGeometry.MASTER_CANVAS_SIZE, 0f),
        )
    }
    val coreGlowBrush = remember(pri, sec) {
        Brush.radialGradient(
            colorStops = arrayOf(
                0.0f to Color.White,
                0.35f to pri.copy(alpha = 0.9f),
                1.0f to sec.copy(alpha = 0f),
            ),
            center = Offset(CrystalGeometry.CORE_CX, CrystalGeometry.CORE_CY),
            radius = CrystalGeometry.CORE_R,
        )
    }

    // Pre-allocate strokes outside draw scope
    val wireframeStroke = remember { Stroke(width = 1.5f, join = StrokeJoin.Round, cap = StrokeCap.Round) }
    val axisStroke = remember {
        Stroke(
            width = 1.5f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 6f), 0f),
        )
    }
    val orbitFarStroke = remember {
        Stroke(
            width = 2f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 12f), 0f),
        )
    }
    val orbitOuterStroke = remember { Stroke(width = 1f) }
    val faceStroke = remember { Stroke(width = 1.5f, join = StrokeJoin.Round, cap = StrokeCap.Round) }
    val baseStroke = remember { Stroke(width = 1.5f, join = StrokeJoin.Round) }

    // Bounded Animatable orbit cycle (< 4.5s) unless disabled or reduced motion is active
    val orbitAnim = remember { Animatable(0f) }
    LaunchedEffect(shouldAnimate) {
        if (!shouldAnimate) {
            orbitAnim.snapTo(0f)
            return@LaunchedEffect
        }
        orbitAnim.snapTo(0f)
        orbitAnim.animateTo(
            targetValue = 360f,
            animationSpec = tween(
                durationMillis = LinkpointCrystalDefaults.BOUNDED_DURATION_MS,
                easing = LinearEasing,
            ),
        )
    }
    val orbitAngle = if (shouldAnimate) orbitAnim.value else 0f

    val paths = CrystalGeometry.paths

    Canvas(
        modifier = modifier
            .crystalImageSemantics(effectiveContentDescription),
    ) {
        val masterSize = CrystalGeometry.MASTER_CANVAS_SIZE
        val scale = min(size.width, size.height) / masterSize
        val tx = (size.width - masterSize * scale) / 2f
        val ty = (size.height - masterSize * scale) / 2f

        withTransform({
            translate(tx, ty)
            scale(scale, scale, Offset.Zero)
        }) {
            // ---- FAR LAYER (Depth model: passes behind the crystal) ----
            paths.wireframeFar.forEach { path ->
                drawPath(path = path, color = outv.copy(alpha = 0.6f), style = wireframeStroke)
            }
            drawPath(path = paths.axisVertical, color = outv.copy(alpha = 0.6f), style = axisStroke)
            drawPath(path = paths.axisHorizontal, color = outv.copy(alpha = 0.6f), style = axisStroke)

            drawPath(path = paths.orbitFarPath, color = sec2.copy(alpha = 0.16f), style = orbitFarStroke)
            drawPath(path = paths.orbitFarOuterPath, color = outv.copy(alpha = 0.55f), style = orbitOuterStroke)

            if (shouldAnimate) {
                for (m in CrystalGeometry.motes) {
                    val motePhaseDeg = (orbitAngle - (m.beginDelaySec / CrystalGeometry.CYCLE_DURATION_SEC) * 360f) % 360f
                    val rad = Math.toRadians(motePhaseDeg.toDouble())
                    val sinVal = sin(rad).toFloat()
                    if (sinVal < 0) { // Far side of orbit
                        val cosVal = cos(rad).toFloat()
                        val cx = CrystalGeometry.CORE_CX + 200f * cosVal
                        val cy = CrystalGeometry.CORE_CY + 65f * sinVal
                        val moteColor = when (m.token) {
                            "pri" -> pri
                            "sec" -> sec
                            "sec2" -> sec2
                            else -> pri
                        }
                        drawCircle(color = moteColor.copy(alpha = 0.6f), radius = m.farR, center = Offset(cx, cy))
                    }
                }
            } else {
                for (m in CrystalGeometry.staticMotesFar) {
                    val moteColor = when (m.token) {
                        "pri" -> pri
                        "sec" -> sec
                        "sec2" -> sec2
                        else -> sec2
                    }
                    drawCircle(color = moteColor.copy(alpha = 0.6f), radius = m.r, center = Offset(m.cx, m.cy))
                }
            }

            // ---- SOLID LAYER: Bottom Pyramid ----
            drawPath(path = paths.botBase, color = surf)
            drawPath(path = paths.botBase, color = sec.copy(alpha = 0.6f), style = baseStroke)

            val botFaces = CrystalGeometry.bot.faces
            for (i in botFaces.indices) {
                val face = botFaces[i]
                val path = paths.botFaces[i]
                val brush = when (face.grad) {
                    FaceGrad.FACE1 -> face1Brush
                    FaceGrad.FACE2 -> face2Brush
                    FaceGrad.FACE3 -> face3Brush
                    FaceGrad.FACE4 -> face4Brush
                }
                drawPath(path = path, brush = brush, alpha = face.opacity)
                drawPath(path = path, color = ink, style = faceStroke)
            }

            // ---- SOLID LAYER: Top Pyramid ----
            drawPath(path = paths.topBase, color = surf)
            drawPath(path = paths.topBase, color = pri.copy(alpha = 0.6f), style = baseStroke)

            val topFaces = CrystalGeometry.top.faces
            for (i in topFaces.indices) {
                val face = topFaces[i]
                val path = paths.topFaces[i]
                val brush = when (face.grad) {
                    FaceGrad.FACE1 -> face1Brush
                    FaceGrad.FACE2 -> face2Brush
                    FaceGrad.FACE3 -> face3Brush
                    FaceGrad.FACE4 -> face4Brush
                }
                drawPath(path = path, brush = brush, alpha = face.opacity)
                drawPath(path = path, color = ink, style = faceStroke)
            }

            // ---- NEAR LAYER (Depth model: passes in front of the crystal) ----
            drawPath(path = paths.orbitNearPath, color = sec2.copy(alpha = 0.38f), style = orbitFarStroke)
            drawPath(path = paths.orbitNearOuterPath, color = outv, style = orbitOuterStroke)

            if (shouldAnimate) {
                for (m in CrystalGeometry.motes) {
                    val motePhaseDeg = (orbitAngle - (m.beginDelaySec / CrystalGeometry.CYCLE_DURATION_SEC) * 360f) % 360f
                    val rad = Math.toRadians(motePhaseDeg.toDouble())
                    val sinVal = sin(rad).toFloat()
                    if (sinVal >= 0) { // Near side of orbit
                        val cosVal = cos(rad).toFloat()
                        val cx = CrystalGeometry.CORE_CX + 200f * cosVal
                        val cy = CrystalGeometry.CORE_CY + 65f * sinVal
                        val moteColor = when (m.token) {
                            "pri" -> pri
                            "sec" -> sec
                            "sec2" -> sec2
                            else -> pri
                        }
                        drawCircle(color = moteColor, radius = m.nearR, center = Offset(cx, cy))
                    }
                }
            } else {
                for (m in CrystalGeometry.staticMotesNear) {
                    val moteColor = when (m.token) {
                        "pri" -> pri
                        "sec" -> sec
                        "sec2" -> sec2
                        else -> pri
                    }
                    drawCircle(color = moteColor, radius = m.r, center = Offset(m.cx, m.cy))
                }
            }

            paths.wireframeNear.forEach { path ->
                drawPath(path = path, color = outv.copy(alpha = 0.6f), style = wireframeStroke)
            }

            // ---- CORE NODE (Illuminated center diamond and glow) ----
            drawCircle(
                brush = coreGlowBrush,
                radius = CrystalGeometry.CORE_R,
                center = Offset(CrystalGeometry.CORE_CX, CrystalGeometry.CORE_CY),
            )
            drawPath(path = paths.coreDiamond, color = ink)
        }
    }
}
