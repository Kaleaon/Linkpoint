package app.linkpoint.viewer.ui.crystal

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import kotlin.math.min

enum class CrystalLoaderVariant {
    Inline,
    Block,
}

object CrystalLoaderDefaults {
    const val DEFAULT_CONTENT_DESCRIPTION = "Loading"
    const val STATIC_CONVERGENCE_PROGRESS = 1f

    /** Single bounded convergence cycle duration (< 4.5s) satisfying WCAG 2.2 SC 2.2.2 (< 5.0s). */
    const val BOUNDED_DURATION_MS = 2_600

    fun isReducedMotion(animatorDurationScale: Float): Boolean = animatorDurationScale <= 0f

    fun buildSemantics(description: String): SemanticsPropertyReceiver.() -> Unit = {
        role = Role.Image
        contentDescription = description
    }
}

internal fun Modifier.crystalImageSemantics(contentDescription: String?): Modifier = if (contentDescription != null) {
    this.semantics(properties = CrystalLoaderDefaults.buildSemantics(contentDescription))
} else {
    this.clearAndSetSemantics {}
}

/**
 * Animated crystal loading indicator matching `src/components/CrystalLoader.jsx`.
 * Two pyramid halves converge into the octahedron with a pulsing core and expanding ring.
 * Respects live reduced motion via [rememberReducedMotionEnabled] by snapping immediately
 * to the converged static crystal frame. When [bounded] is `true` (e.g. persistent banners
 * beside interactive UI), runs a single bounded [Animatable] cycle under 4.5 seconds
 * ([CrystalLoaderDefaults.BOUNDED_DURATION_MS]) and settles in the converged frame.
 */
@Composable
fun CrystalLoader(
    modifier: Modifier = Modifier,
    size: Dp? = null,
    variant: CrystalLoaderVariant = CrystalLoaderVariant.Block,
    contentDescription: String? = CrystalLoaderDefaults.DEFAULT_CONTENT_DESCRIPTION,
    bounded: Boolean = false,
) {
    val reducedMotion = rememberReducedMotionEnabled()
    // The English DEFAULT_CONTENT_DESCRIPTION stays as the pure-JVM test
    // seam; the production composable resolves the default description
    // from string resources so TalkBack speaks it in the app locale. A
    // null (decorative) or caller-supplied custom description passes
    // through unchanged.
    val localizedDefaultDescription = stringResource(R.string.shell_crystal_loader_content_description)
    val effectiveContentDescription =
        if (contentDescription == CrystalLoaderDefaults.DEFAULT_CONTENT_DESCRIPTION) {
            localizedDefaultDescription
        } else {
            contentDescription
        }

    val colorScheme = MaterialTheme.colorScheme

    val pri = colorScheme.primary
    val priC = colorScheme.primaryContainer
    val sec = colorScheme.secondary
    val sec2 = colorScheme.tertiary
    val outv = colorScheme.outlineVariant

    // Pre-allocate brushes outside draw scope
    val gradA = remember(pri, priC) {
        Brush.linearGradient(
            colors = listOf(pri, priC),
            start = Offset(0f, 0f),
            end = Offset(CrystalGeometry.MASTER_CANVAS_SIZE, CrystalGeometry.MASTER_CANVAS_SIZE),
        )
    }
    val gradB = remember(sec2, sec) {
        Brush.linearGradient(
            colors = listOf(sec2, sec),
            start = Offset(CrystalGeometry.MASTER_CANVAS_SIZE, 0f),
            end = Offset(0f, CrystalGeometry.MASTER_CANVAS_SIZE),
        )
    }
    val gradCore = remember(pri) {
        Brush.radialGradient(
            colorStops = arrayOf(
                0.0f to Color.White.copy(alpha = 0.95f),
                0.55f to pri.copy(alpha = 0.8f),
                1.0f to pri.copy(alpha = 0f),
            ),
            center = Offset(CrystalGeometry.CORE_CX, CrystalGeometry.CORE_CY),
            radius = CrystalGeometry.LOADER_R,
        )
    }

    // Pre-allocate stroke styles outside draw scope
    val outlineStroke = remember { Stroke(width = 1f, join = StrokeJoin.Round) }
    val ridgeStroke = remember { Stroke(width = 1f) }
    val ringStroke = remember { Stroke(width = 1f) }

    // Bounded or active-operation Animatable cycle; snaps immediately when reduced motion is enabled.
    val convergence = remember {
        Animatable(if (reducedMotion) CrystalLoaderDefaults.STATIC_CONVERGENCE_PROGRESS else 0f)
    }
    LaunchedEffect(reducedMotion, bounded) {
        if (reducedMotion) {
            convergence.snapTo(CrystalLoaderDefaults.STATIC_CONVERGENCE_PROGRESS)
            return@LaunchedEffect
        }
        if (bounded) {
            convergence.snapTo(0f)
            convergence.animateTo(
                targetValue = CrystalLoaderDefaults.STATIC_CONVERGENCE_PROGRESS,
                animationSpec = keyframes {
                    durationMillis = CrystalLoaderDefaults.BOUNDED_DURATION_MS
                    0f at 0 using FastOutSlowInEasing
                    0f at 260 using FastOutSlowInEasing
                    1f at 1100 using FastOutSlowInEasing
                    0.35f at 1800 using FastOutSlowInEasing
                    CrystalLoaderDefaults.STATIC_CONVERGENCE_PROGRESS at CrystalLoaderDefaults.BOUNDED_DURATION_MS using FastOutSlowInEasing
                },
            )
        } else {
            while (true) {
                convergence.snapTo(0f)
                convergence.animateTo(
                    targetValue = 0f,
                    animationSpec = keyframes {
                        durationMillis = CrystalLoaderDefaults.BOUNDED_DURATION_MS
                        0f at 0 using FastOutSlowInEasing
                        0f at 312 using FastOutSlowInEasing
                        1f at 1040 using FastOutSlowInEasing
                        1f at 1612 using FastOutSlowInEasing
                        0f at 2288 using FastOutSlowInEasing
                        0f at CrystalLoaderDefaults.BOUNDED_DURATION_MS using FastOutSlowInEasing
                    },
                )
            }
        }
    }
    val defaultDp = if (variant == CrystalLoaderVariant.Inline) 16.dp else 88.dp
    val targetDp = size ?: defaultDp
    val effectiveModifier = modifier
        .defaultMinSize(minWidth = targetDp, minHeight = targetDp)
        .let { if (size != null) it.size(size) else it }
        .crystalImageSemantics(effectiveContentDescription)

    val paths = CrystalGeometry.paths

    Canvas(modifier = effectiveModifier) {
        // Read the animated value in the draw phase, not composition:
        // reading convergence.value while composing recomposed the whole
        // loader on every animation frame for the full cycle, competing
        // with the work the loader is waiting on. A draw-phase snapshot
        // read invalidates only the draw.
        val convergenceProgress = if (reducedMotion) {
            CrystalLoaderDefaults.STATIC_CONVERGENCE_PROGRESS
        } else {
            convergence.value
        }
        val masterSize = CrystalGeometry.MASTER_CANVAS_SIZE
        val scaleFactor = min(this.size.width, this.size.height) / masterSize
        val tx = (this.size.width - masterSize * scaleFactor) / 2f
        val ty = (this.size.height - masterSize * scaleFactor) / 2f

        val topTranslateY = -64f * (1f - convergenceProgress)
        val botTranslateY = 64f * (1f - convergenceProgress)
        val coreScale = 0.55f + (1.1f - 0.55f) * convergenceProgress
        val coreOpacity = 0.2f + (1.0f - 0.2f) * convergenceProgress
        val ringRadius = 25.6f + (128f - 25.6f) * convergenceProgress
        val ringOpacity = 0.15f + (0.5f - 0.15f) * convergenceProgress

        withTransform({
            translate(tx, ty)
            scale(scaleFactor, scaleFactor, Offset.Zero)
        }) {
            // ---- Animated Ring ----
            drawCircle(
                color = pri,
                radius = ringRadius,
                center = Offset(CrystalGeometry.CORE_CX, CrystalGeometry.CORE_CY),
                style = ringStroke,
                alpha = ringOpacity,
            )

            // ---- Bottom Pyramid (Converging) ----
            withTransform({
                translate(0f, botTranslateY)
            }) {
                val botFaces = CrystalGeometry.bot.faces
                // Face 0: gradB, opacity bot.faces[0].opacity (0.9)
                drawPath(paths.botFaces[0], brush = gradB, alpha = botFaces[0].opacity)
                drawPath(paths.botFaces[0], color = outv, style = outlineStroke)

                // Face 1: gradA, opacity bot.faces[1].opacity (0.9)
                drawPath(paths.botFaces[1], brush = gradA, alpha = botFaces[1].opacity)
                drawPath(paths.botFaces[1], color = outv, style = outlineStroke)

                // Face 2: gradB, opacity 0.6
                drawPath(paths.botFaces[2], brush = gradB, alpha = 0.6f)
                drawPath(paths.botFaces[2], color = outv, style = outlineStroke)

                // Face 3: gradA, opacity 0.6
                drawPath(paths.botFaces[3], brush = gradA, alpha = 0.6f)
                drawPath(paths.botFaces[3], color = outv, style = outlineStroke)

                // Ridge
                drawPath(paths.botRidge, color = sec.copy(alpha = 0.45f), style = ridgeStroke)
            }

            // ---- Top Pyramid (Converging) ----
            withTransform({
                translate(0f, topTranslateY)
            }) {
                val topFaces = CrystalGeometry.top.faces
                // Face 0: gradA, opacity top.faces[0].opacity (1.0)
                drawPath(paths.topFaces[0], brush = gradA, alpha = topFaces[0].opacity)
                drawPath(paths.topFaces[0], color = outv, style = outlineStroke)

                // Face 1: gradB, opacity top.faces[1].opacity (1.0)
                drawPath(paths.topFaces[1], brush = gradB, alpha = topFaces[1].opacity)
                drawPath(paths.topFaces[1], color = outv, style = outlineStroke)

                // Face 2: gradA, opacity 0.6
                drawPath(paths.topFaces[2], brush = gradA, alpha = 0.6f)
                drawPath(paths.topFaces[2], color = outv, style = outlineStroke)

                // Face 3: gradB, opacity 0.6
                drawPath(paths.topFaces[3], brush = gradB, alpha = 0.6f)
                drawPath(paths.topFaces[3], color = outv, style = outlineStroke)

                // Ridge
                drawPath(paths.topRidge, color = pri.copy(alpha = 0.45f), style = ridgeStroke)
            }

            // ---- Pulsing Core Node ----
            withTransform({
                scale(coreScale, coreScale, Offset(CrystalGeometry.CORE_CX, CrystalGeometry.CORE_CY))
            }) {
                drawCircle(
                    brush = gradCore,
                    radius = CrystalGeometry.LOADER_R,
                    center = Offset(CrystalGeometry.CORE_CX, CrystalGeometry.CORE_CY),
                    alpha = coreOpacity,
                )
            }
        }
    }
}
