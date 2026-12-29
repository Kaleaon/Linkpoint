package app.linkpoint.viewer.ui.logo

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsPropertyReceiver
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * The canonical Linkpoint logo, ported 1:1 from the design system's
 * `LinkpointCanvasLogo.tsx` drawing core per `docs/linkpoint-logo-spec.md`
 * (linkpoint-design is the design authority; this file follows the spec's
 * geometry, 6000 ms cycle, z-order and colour-role contract exactly).
 *
 * Colour roles — the whole contract. Every colour is read live from the
 * current Material theme on every recomposition; nothing is cached into
 * the animation state, so a theme switch recolours the next frame:
 *   pri←primary, priC←primaryContainer, sec←secondary, sec2←tertiary,
 *   outv←outline, surf←surface, ink←onSurface, ink2←onSurfaceVariant,
 *   bg←background. The only non-theme colour is the core's white-hot
 *   centre, a fixed highlight per the spec.
 *
 * This supersedes the older crystal mark in `ui/crystal` (which follows
 * the retired `LinkpointLogo.jsx` geometry) for logo duty: splash,
 * loading, login header, settings/about. The crystal loader widgets
 * remain in use as small inline spinners.
 */

data class LinkpointLogoColours(
    val pri: Color,
    val priC: Color,
    val sec: Color,
    val sec2: Color,
    val outv: Color,
    val surf: Color,
    val ink: Color,
    val ink2: Color,
    val bg: Color,
)

/** The spec's role mapping, read from the active Material colour scheme. */
@Composable
fun linkpointLogoColours(): LinkpointLogoColours {
    val s = MaterialTheme.colorScheme
    return LinkpointLogoColours(
        pri = s.primary,
        priC = s.primaryContainer,
        sec = s.secondary,
        sec2 = s.tertiary,
        outv = s.outline,
        surf = s.surface,
        ink = s.onSurface,
        ink2 = s.onSurfaceVariant,
        bg = s.background,
    )
}

enum class LinkpointLogoVariant(val logicalHeight: Float) {
    /** Mark + LINKPOINT / SECONDLIFE COMMUNICATOR lockup, 512×580. */
    Full(580f),

    /** Mark only, 512×512 — icons, splash, headers. */
    Mark(512f),
}

object LinkpointLogoSpec {
    const val WIDTH = 512f
    const val CYCLE_MS = 6000L

    /** Bounded decorative intro duration (< 4.5s) satisfying WCAG 2.2 SC 2.2.2 (< 5.0s). */
    const val BOUNDED_DURATION_MS = 4_200
    const val DEFAULT_CONTENT_DESCRIPTION = "Linkpoint logo"
    const val DEFAULT_FULL_CONTENT_DESCRIPTION = "Linkpoint, SecondLife Communicator"
    const val LOCKUP_TITLE = "LINKPOINT"
    const val LOCKUP_SUBTITLE = "SECONDLIFE COMMUNICATOR"

    /** Pure reduced-motion gate: false when [animated] is false or system animator scale is 0. */
    fun shouldAnimate(animated: Boolean, animatorDurationScale: Float): Boolean = animated && animatorDurationScale > 0f

    /**
     * Resolves accessible description for [variant]:
     * - `null` stays `null` so decorative logos beside a `"Linkpoint"` heading emit no duplicate stop.
     * - Default `"Linkpoint logo"` upgrades to `"Linkpoint, SecondLife Communicator"` for [LinkpointLogoVariant.Full].
     */
    fun resolveContentDescription(
        variant: LinkpointLogoVariant,
        contentDescription: String?,
    ): String? {
        if (contentDescription == null) return null
        return if (variant == LinkpointLogoVariant.Full && contentDescription == DEFAULT_CONTENT_DESCRIPTION) {
            DEFAULT_FULL_CONTENT_DESCRIPTION
        } else {
            contentDescription
        }
    }

    /**
     * Resolves lockup title & subtitle colours from theme text tokens (`ink` / `ink2`)
     * enforcing WCAG AA >= 4.5:1 text contrast against both `bg` and `surf`.
     */
    fun resolveLockupTextColours(colours: LinkpointLogoColours): Pair<Color, Color> {
        val title = ColorContrast.ensureMinContrastAgainstBoth(
            colours.ink,
            colours.bg,
            colours.surf,
            ColorContrast.WCAG_AA_TEXT,
        )
        val subtitle = ColorContrast.ensureMinContrastAgainstBoth(
            colours.ink2,
            colours.bg,
            colours.surf,
            ColorContrast.WCAG_AA_TEXT,
        )
        return title to subtitle
    }

    /**
     * Computes lockup base font sizes in `.sp` from container width in `dp` WITHOUT dividing
     * by `fontScale`, so Android system font scaling (100%..200%) scales rendered text linearly.
     */
    fun lockupFontSizesSp(containerWidthDp: Float): Pair<Float, Float> {
        val effectiveWidthDp = if (containerWidthDp.isFinite() && containerWidthDp > 0f) {
            containerWidthDp
        } else {
            256f
        }
        val titleSp = (effectiveWidthDp * 0.074f).coerceIn(14f, 28f)
        val subtitleSp = (effectiveWidthDp * 0.043f).coerceIn(11f, 16f)
        return titleSp to subtitleSp
    }

    /** Effective pixel height of lockup text for a given `.sp` size, [density], and [fontScale]. */
    fun scaledTextPx(sizeSp: Float, density: Float, fontScale: Float): Float = sizeSp * density * fontScale

    fun buildImageSemantics(resolvedDescription: String): SemanticsPropertyReceiver.() -> Unit = {
        role = Role.Image
        contentDescription = resolvedDescription
    }

    /** Animation state for one instant of the cycle. Pure math, per spec §"The 6000 ms cycle". */
    class CycleState(
        val topRotation: Double,
        val bottomRotation: Double,
        val gap: Double,
        val coreScale: Double,
        val coreOpacity: Double,
        val coreRotation: Double,
    )

    private fun ease(p: Double) = 0.5 - cos(p * Math.PI) / 2

    fun cycleState(timeMs: Long): CycleState {
        val t = (timeMs % CYCLE_MS) / CYCLE_MS.toDouble()
        val cycle = timeMs / CYCLE_MS
        var cycleRotation = 0.0
        when {
            t <= 0.15 -> cycleRotation = 0.0

            // dead stop
            t <= 0.35 -> {
                val tau = t - 0.15
                cycleRotation = 5 * Math.PI * tau * tau
            }

            t <= 0.65 -> {
                val tau = t - 0.35
                cycleRotation = 0.2 * Math.PI + 2 * Math.PI * tau
            }

            t <= 0.85 -> {
                val tau = t - 0.65
                cycleRotation = 0.8 * Math.PI + 2 * Math.PI * tau - 5 * Math.PI * tau * tau
            }

            else -> cycleRotation = Math.PI // dead stop, exactly 180°
        }
        val totalRotation = cycle * Math.PI + cycleRotation

        var gap = 0.0
        when {
            t <= 0.15 || t > 0.85 -> gap = 0.0
            t <= 0.35 -> gap = 86 * ease((t - 0.15) / 0.2)
            t <= 0.65 -> gap = 86.0
            else -> gap = 86 * (1 - ease((t - 0.65) / 0.2))
        }

        var coreScale = 1.0
        var coreOpacity = 0.8
        var coreRot = 0.0
        when {
            t <= 0.25 -> Unit

            // rest
            t <= 0.35 -> {
                val e = ease((t - 0.25) / 0.1)
                coreScale = 1 - 0.4 * e
                coreOpacity = 0.8 + 0.2 * e
                coreRot = Math.PI * e
            }

            t <= 0.65 -> {
                coreScale = 0.6
                coreOpacity = 1.0
                coreRot = Math.PI
            }

            t <= 0.75 -> {
                val e = ease((t - 0.65) / 0.1)
                coreScale = 0.6 + 0.4 * e
                coreOpacity = 1.0 - 0.2 * e
                coreRot = Math.PI + Math.PI * e
            }

            else -> coreRot = Math.PI * 2
        }
        return CycleState(totalRotation, -totalRotation, gap, coreScale, coreOpacity, coreRot)
    }
}

private class Mote(val angleOffset: Double, val radiusX: Double, val radiusY: Double, val speed: Double, val size: Double, val usePri: Boolean)

private val MOTES: List<Mote> = List(12) { i ->
    Mote(
        angleOffset = (i / 12.0) * Math.PI * 2,
        radiusX = if (i % 2 == 0) 190.0 else 210.0,
        radiusY = if (i % 2 == 0) 76.0 else 84.0,
        speed = if (i % 2 == 0) 1.0 else 1.2,
        size = if (i % 3 == 0) 3.0 else 2.0,
        usePri = i % 3 == 0,
    )
}

private fun DrawScope.polygonPath(points: List<Offset>): Path {
    val p = Path()
    p.moveTo(points[0].x, points[0].y)
    for (i in 1 until points.size) p.lineTo(points[i].x, points[i].y)
    p.close()
    return p
}

private fun DrawScope.drawPolygon(points: List<Offset>, fill: Color?, stroke: Color?) {
    val path = polygonPath(points)
    if (fill != null) drawPath(path, fill)
    if (stroke != null) drawPath(path, stroke, style = Stroke(width = 1.5f, join = StrokeJoin.Round, cap = StrokeCap.Round))
}

private fun DrawScope.drawPolyline(points: List<Offset>, stroke: Color, width: Float = 1.5f, alpha: Float = 1f, dash: FloatArray? = null) {
    val p = Path()
    p.moveTo(points[0].x, points[0].y)
    for (i in 1 until points.size) p.lineTo(points[i].x, points[i].y)
    drawPath(
        p,
        stroke.copy(alpha = alpha),
        style = Stroke(width = width, join = StrokeJoin.Round, cap = StrokeCap.Round, pathEffect = dash?.let { PathEffect.dashPathEffect(it, 0f) }),
    )
}

private fun DrawScope.drawEllipseHalf(rx: Float, ry: Float, stroke: Color, width: Float, alpha: Float, isTop: Boolean, dash: FloatArray? = null) {
    // Compose arc angles: 0° at 3 o'clock, positive clockwise (y-down).
    // Canvas far (upper) half spans 180°→360°; near (lower) half 0°→180°.
    drawArc(
        color = stroke.copy(alpha = alpha),
        startAngle = if (isTop) 180f else 0f,
        sweepAngle = 180f,
        useCenter = false,
        topLeft = Offset(256f - rx, 256f - ry),
        size = Size(rx * 2, ry * 2),
        style = Stroke(width = width, cap = StrokeCap.Round, pathEffect = dash?.let { PathEffect.dashPathEffect(it, 0f) }),
    )
}

/** Face gradient pair for a face at [ang], per the spec's segment palettes. */
private fun gradientColors(ang: Double, isTop: Boolean, v: LinkpointLogoColours): Pair<Color, Color> {
    val twoPi = Math.PI * 2
    val shifted = ((ang - Math.PI / 4) % twoPi + twoPi) % twoPi
    val segment = floor(shifted / (Math.PI / 2)).toInt() % 4
    val t = ((shifted % (Math.PI / 2)) / (Math.PI / 2)).toFloat()
    val palette: List<Pair<Color, Color>> = if (isTop) {
        listOf(v.sec2 to v.sec, v.pri to v.priC, v.priC to v.surf, v.sec to v.surf)
    } else {
        listOf(v.sec to v.surf, v.pri to v.sec2, v.sec2 to v.priC, v.surf to v.sec)
    }
    val c1 = palette[segment]
    val c2 = palette[(segment + 1) % 4]
    return lerp(c1.first, c2.first, t) to lerp(c1.second, c2.second, t)
}

private fun DrawScope.drawPyramid(isTop: Boolean, gap: Double, rotation: Double, v: LinkpointLogoColours) {
    val cyOffset = if (isTop) -gap else gap
    val apex = Offset(256f, (256 + cyOffset + if (isTop) -165 else 165).toFloat())
    val baseVerts = List(4) { i ->
        val ang = rotation + i * Math.PI / 2
        Offset((256 + 150 * cos(ang)).toFloat(), (256 + cyOffset + 66 * sin(ang)).toFloat())
    }

    // Base cap — the inner floor visible while the halves are separated.
    drawPath(polygonPath(baseVerts), v.surf)
    drawPath(
        polygonPath(baseVerts),
        (if (isTop) v.pri else v.sec).copy(alpha = 0.6f),
        style = Stroke(width = 1.5f, join = StrokeJoin.Round, cap = StrokeCap.Round),
    )

    // Faces, back-face culled via the 2D cross product.
    for (i in 0 until 4) {
        val v1 = baseVerts[i]
        val v2 = baseVerts[(i + 1) % 4]
        val cross = if (isTop) {
            (v1.x - apex.x) * (v2.y - apex.y) - (v1.y - apex.y) * (v2.x - apex.x)
        } else {
            (v2.x - apex.x) * (v1.y - apex.y) - (v2.y - apex.y) * (v1.x - apex.x)
        }
        if (cross > 0) {
            val faceAngle = rotation + i * Math.PI / 2 + Math.PI / 4
            val (colorA, colorB) = gradientColors(faceAngle, isTop, v)
            val mid = Offset((v1.x + v2.x) / 2, (v1.y + v2.y) / 2)
            val brush = Brush.linearGradient(listOf(colorA, colorB), start = apex, end = mid)
            val tri = if (isTop) listOf(apex, v1, v2) else listOf(apex, v2, v1)
            val path = polygonPath(tri)
            drawPath(path, brush)
            drawPath(path, v.ink, style = Stroke(width = 1.5f, join = StrokeJoin.Round, cap = StrokeCap.Round))
        }
    }
}

/**
 * Draws one frame of the logo mark into the current DrawScope (512×512 coordinate space).
 * Lockup text for the Full variant is rendered via composable [Text] nodes outside the Canvas
 * so Android system `fontScale` (up to 200%) scales and wraps cleanly without clipping.
 */
private fun DrawScope.drawLogoMark(v: LinkpointLogoColours, timeMs: Long, plate: Boolean) {
    if (plate) drawRect(v.bg, size = Size(LinkpointLogoSpec.WIDTH, LinkpointLogoVariant.Mark.logicalHeight))
    val st = LinkpointLogoSpec.cycleState(timeMs)

    // Z1: far motes (behind the crystal, y < 256).
    for (m in MOTES) {
        val angle = timeMs * 0.0005 * m.speed + m.angleOffset
        val x = 256 + m.radiusX * cos(angle)
        val y = 256 + m.radiusY * sin(angle)
        if (y < 256) {
            val depthAlpha = max(0.1, (y - (256 - m.radiusY)) / m.radiusY)
            drawCircle(
                (if (m.usePri) v.pri else v.sec2).copy(alpha = (depthAlpha * 0.6).toFloat()),
                radius = m.size.toFloat(),
                center = Offset(x.toFloat(), y.toFloat()),
            )
        }
    }

    // Z2: far ring + axes.
    drawPolyline(listOf(Offset(106f, 256f), Offset(256f, 190f), Offset(406f, 256f)), v.outv, alpha = 0.6f)
    drawPolyline(listOf(Offset(82f, 256f), Offset(256f, 180f), Offset(430f, 256f)), v.outv, alpha = 0.6f)
    drawPolyline(listOf(Offset(256f, 20f), Offset(256f, 492f)), v.outv, alpha = 0.6f, dash = floatArrayOf(4f, 6f))
    drawPolyline(listOf(Offset(22f, 256f), Offset(490f, 256f)), v.outv, alpha = 0.6f, dash = floatArrayOf(4f, 6f))
    drawEllipseHalf(190f, 76f, v.sec2, 2f, 0.16f, isTop = true, dash = floatArrayOf(4f, 12f))
    drawEllipseHalf(210f, 84f, v.outv, 1f, 0.55f, isTop = true)

    // Z3 + Z4: bottom pyramid, then top pyramid (counter-rotating).
    drawPyramid(isTop = false, gap = st.gap, rotation = st.bottomRotation, v = v)
    drawPyramid(isTop = true, gap = st.gap, rotation = st.topRotation, v = v)

    // Z4.5: core node — radial glow + ink diamond, inside the pulse transform.
    val blur = max(0.0, 20 * (1 - (st.coreScale - 0.6) / 0.4))
    withTransform({
        translate(256f, 256f)
        scale(st.coreScale.toFloat(), st.coreScale.toFloat(), Offset.Zero)
        rotate(Math.toDegrees(st.coreRotation).toFloat(), Offset.Zero)
    }) {
        if (blur > 0.5) {
            // Canvas shadowBlur glow, approximated with a soft halo disc.
            drawCircle(
                Brush.radialGradient(
                    colorStops = arrayOf(0f to v.pri.copy(alpha = (0.30f * st.coreOpacity).toFloat()), 1f to v.pri.copy(alpha = 0f)),
                    center = Offset.Zero,
                    radius = (45 + blur).toFloat(),
                ),
                radius = (45 + blur).toFloat(),
                center = Offset.Zero,
            )
        }
        drawCircle(
            Brush.radialGradient(
                colorStops = arrayOf(
                    0f to Color.White.copy(alpha = st.coreOpacity.toFloat()),
                    0.35f to v.pri.copy(alpha = (0.9 * st.coreOpacity).toFloat()),
                    1f to v.sec.copy(alpha = 0f),
                ),
                center = Offset.Zero,
                radius = 45f,
            ),
            radius = 45f,
            center = Offset.Zero,
        )
        drawPolygon(
            listOf(Offset(-14f, 0f), Offset(0f, -14f), Offset(14f, 0f), Offset(0f, 14f)),
            fill = v.ink.copy(alpha = st.coreOpacity.toFloat()),
            stroke = null,
        )
    }

    // Z5: near motes (in front, y >= 256), with a soft glow halo (canvas shadowBlur).
    for (m in MOTES) {
        val angle = timeMs * 0.0005 * m.speed + m.angleOffset
        val x = 256 + m.radiusX * cos(angle)
        val y = 256 + m.radiusY * sin(angle)
        if (y >= 256) {
            val depthAlpha = max(0.4, (y - 256) / m.radiusY)
            val r = (m.size + depthAlpha * 1.5).toFloat()
            val color = if (m.usePri) v.pri else v.sec2
            drawCircle(color.copy(alpha = (depthAlpha * 0.35).toFloat()), radius = r + 4f, center = Offset(x.toFloat(), y.toFloat()))
            drawCircle(color.copy(alpha = depthAlpha.toFloat()), radius = r, center = Offset(x.toFloat(), y.toFloat()))
        }
    }

    // Z6: near ring.
    drawEllipseHalf(190f, 76f, v.sec2, 2f, 0.38f, isTop = false, dash = floatArrayOf(4f, 12f))
    drawEllipseHalf(210f, 84f, v.outv, 1f, 1.0f, isTop = false)
    drawPolyline(listOf(Offset(406f, 256f), Offset(256f, 322f), Offset(106f, 256f)), v.outv, alpha = 0.6f)
    drawPolyline(listOf(Offset(430f, 256f), Offset(256f, 332f), Offset(82f, 256f)), v.outv, alpha = 0.6f)
}

internal fun Modifier.linkpointLogoSemantics(
    variant: LinkpointLogoVariant,
    contentDescription: String?,
): Modifier {
    val resolved = LinkpointLogoSpec.resolveContentDescription(variant, contentDescription)
    return when {
        resolved == null -> this.clearAndSetSemantics {}
        variant == LinkpointLogoVariant.Full -> this.semantics(mergeDescendants = true, properties = LinkpointLogoSpec.buildImageSemantics(resolved))
        else -> this.clearAndSetSemantics(LinkpointLogoSpec.buildImageSemantics(resolved))
    }
}

/**
 * The Linkpoint logo. By default ([bounded] = true), runs a single bounded
 * [Animatable] cycle ([LinkpointLogoSpec.BOUNDED_DURATION_MS] = 4200 ms, under 4.5 s)
 * and settles gently into the static closed octahedron per WCAG 2.2 SC 2.2.2.
 * Essential active-connection screens may pass `bounded = false` to loop while
 * connecting. With [animated] off — or live reduced motion active via
 * [rememberReducedMotionEnabled] — it snaps immediately to the static frame (`t = 0`).
 */
@Composable
fun LinkpointLogo(
    modifier: Modifier = Modifier,
    variant: LinkpointLogoVariant = LinkpointLogoVariant.Mark,
    animated: Boolean = true,
    plate: Boolean = false,
    colours: LinkpointLogoColours = linkpointLogoColours(),
    contentDescription: String? = LinkpointLogoSpec.DEFAULT_CONTENT_DESCRIPTION,
    bounded: Boolean = true,
) {
    val reducedMotion = rememberReducedMotionEnabled()
    // The English DEFAULT_* constants stay as the pure-JVM test seam; the
    // production composable resolves the default description from string
    // resources so TalkBack speaks it in the app locale. A null (decorative)
    // or caller-supplied custom description is passed through unchanged.
    val localizedDefaultDescription = stringResource(R.string.shell_logo_content_description)
    val localizedFullDescription = stringResource(R.string.shell_logo_full_content_description)
    val effectiveContentDescription = when {
        contentDescription == null -> null

        contentDescription == LinkpointLogoSpec.DEFAULT_CONTENT_DESCRIPTION &&
            variant == LinkpointLogoVariant.Full -> localizedFullDescription

        contentDescription == LinkpointLogoSpec.DEFAULT_CONTENT_DESCRIPTION ->
            localizedDefaultDescription

        contentDescription == LinkpointLogoSpec.DEFAULT_FULL_CONTENT_DESCRIPTION ->
            localizedFullDescription

        else -> contentDescription
    }
    val isStatic = !animated || reducedMotion

    val animProgress = remember { Animatable(0f) }
    var running by remember { mutableStateOf(true) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START, Lifecycle.Event.ON_RESUME -> running = true
                Lifecycle.Event.ON_STOP, Lifecycle.Event.ON_PAUSE -> running = false
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(running, isStatic, bounded) {
        if (isStatic) {
            animProgress.snapTo(0f)
            return@LaunchedEffect
        }
        if (!running) return@LaunchedEffect
        if (bounded) {
            if (animProgress.value < 1f) {
                val remainingMs = ((1f - animProgress.value) * LinkpointLogoSpec.BOUNDED_DURATION_MS)
                    .toInt()
                    .coerceAtLeast(1)
                animProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = remainingMs, easing = LinearEasing),
                )
            }
        } else {
            while (true) {
                val remainingFraction = (1f - animProgress.value).coerceIn(0f, 1f)
                val remainingMs = (remainingFraction * LinkpointLogoSpec.CYCLE_MS)
                    .toInt()
                    .coerceAtLeast(1)
                animProgress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = remainingMs, easing = LinearEasing),
                )
                animProgress.snapTo(0f)
            }
        }
    }

    val frameTimeMs = if (isStatic) 0L else (animProgress.value * LinkpointLogoSpec.CYCLE_MS).toLong()

    if (variant == LinkpointLogoVariant.Mark) {
        Canvas(
            modifier = modifier
                .aspectRatio(1f)
                .linkpointLogoSemantics(variant, effectiveContentDescription),
        ) {
            val scale = min(size.width, size.height) / LinkpointLogoSpec.WIDTH
            val tx = (size.width - LinkpointLogoSpec.WIDTH * scale) / 2f
            val ty = (size.height - LinkpointLogoSpec.WIDTH * scale) / 2f
            withTransform({
                translate(tx, ty)
                scale(scale, scale, Offset.Zero)
            }) {
                drawLogoMark(colours, frameTimeMs, plate)
            }
        }
    } else {
        val (titleColour, subtitleColour) = remember(colours) {
            LinkpointLogoSpec.resolveLockupTextColours(colours)
        }
        val typography = MaterialTheme.typography
        BoxWithConstraints(
            modifier = modifier
                .then(if (plate) Modifier.background(colours.bg) else Modifier)
                .linkpointLogoSemantics(variant, effectiveContentDescription),
            contentAlignment = Alignment.Center,
        ) {
            val hasBoundedWidth = constraints.hasBoundedWidth
            val hasBoundedHeight = constraints.hasBoundedHeight
            val widthDp = if (hasBoundedWidth) maxWidth.value else 256f
            val (titleSp, subtitleSp) = LinkpointLogoSpec.lockupFontSizesSp(widthDp)
            val columnModifier = if (hasBoundedWidth) {
                Modifier.fillMaxWidth()
            } else {
                Modifier.widthIn(max = 256.dp)
            }

            Column(
                modifier = columnModifier.then(if (plate) Modifier.padding(bottom = 8.dp) else Modifier),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                val markModifier = if (hasBoundedHeight) {
                    Modifier
                        .weight(1f, fill = false)
                        .aspectRatio(1f)
                } else {
                    Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                }
                Canvas(modifier = markModifier) {
                    val scale = min(size.width, size.height) / LinkpointLogoSpec.WIDTH
                    val tx = (size.width - LinkpointLogoSpec.WIDTH * scale) / 2f
                    val ty = (size.height - LinkpointLogoSpec.WIDTH * scale) / 2f
                    withTransform({
                        translate(tx, ty)
                        scale(scale, scale, Offset.Zero)
                    }) {
                        drawLogoMark(colours, frameTimeMs, plate = false)
                    }
                }
                Spacer(Modifier.height(4.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = LinkpointLogoSpec.LOCKUP_TITLE,
                        color = titleColour,
                        style = typography.titleMedium.copy(
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = titleSp.sp,
                            lineHeight = (titleSp * 1.2f).sp,
                            letterSpacing = 0.14.em,
                        ),
                        textAlign = TextAlign.Center,
                        softWrap = true,
                        overflow = TextOverflow.Visible,
                    )
                    Text(
                        text = LinkpointLogoSpec.LOCKUP_SUBTITLE,
                        color = subtitleColour,
                        style = typography.labelMedium.copy(
                            fontWeight = FontWeight.Medium,
                            fontSize = subtitleSp.sp,
                            lineHeight = (subtitleSp * 1.25f).sp,
                            letterSpacing = 0.12.em,
                        ),
                        textAlign = TextAlign.Center,
                        softWrap = true,
                        overflow = TextOverflow.Visible,
                    )
                }
            }
        }
    }
}
