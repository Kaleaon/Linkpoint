package app.linkpoint.viewer.ui.components

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.theme.LocalGlassEffectsEnabled
import app.linkpoint.viewer.theme.LocalLinkpoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Pure AGSL shader source strings for Android 13+ (API 33+) [RuntimeShader] rendering.
 * Kept as public constants so JVM contract tests can validate shader syntax & uniforms.
 */
object LiquidGlassShaderSources {
    /**
     * Optical Liquid Glass panel shader:
     * - Rounded-rectangle signed distance field (SDF) for capsule/card Fresnel bevels
     * - Subtle chromatic edge dispersion derived from theme tint, accent & highlight colors
     * - Curved upper specular meniscus + soft bottom internal caustic reflection
     * - Subtle frosted micro-grain diffusion
     */
    const val REFRACTIVE_GLASS_AGSL: String = """
        uniform float2 uResolution;
        uniform float uCornerRadius;
        uniform float4 uTint;
        uniform float4 uAccent;
        uniform float4 uHighlight;
        uniform float uRefraction;
        uniform float uIsLight;

        float sdRoundBox(float2 p, float2 b, float r) {
            float2 q = abs(p) - b + float2(r);
            return min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - r;
        }

        half4 main(float2 fragCoord) {
            float2 res = max(uResolution, float2(1.0, 1.0));
            float2 uv = fragCoord / res;
            float2 halfSize = res * 0.5;
            float2 p = fragCoord - halfSize;
            float r = min(uCornerRadius, min(halfSize.x, halfSize.y));
            float d = sdRoundBox(p, halfSize, r);

            // Edge Fresnel refraction factor strongest within outer 14px rim
            float edgeDist = clamp(-d / max(14.0, r * 0.65), 0.0, 1.0);
            float fresnel = pow(1.0 - edgeDist, 2.2) * uRefraction;

            // Curved upper glass specular meniscus
            float meniscusCurve = 0.24 + 0.07 * sin(uv.x * 3.14159);
            float topSpecular = smoothstep(meniscusCurve, 0.0, uv.y) * (0.20 + 0.14 * uIsLight) * uRefraction;

            // Bottom internal caustic glow
            float bottomCaustic = smoothstep(0.68, 1.0, uv.y) * (1.0 - abs(uv.x - 0.5) * 1.4) * 0.14 * uRefraction;

            // Subtle refractive dispersion shift across left/right edges
            float sideBias = (uv.x - 0.5) * 2.0;
            float3 dispersion = mix(uAccent.rgb, uHighlight.rgb, clamp(0.5 + sideBias * 0.35, 0.0, 1.0));

            // Micro-frosted optical dither
            float grain = fract(sin(dot(fragCoord, float2(12.9898, 78.233))) * 43758.5453) - 0.5;
            float frostNoise = grain * (0.018 * uRefraction);

            float3 rgb = uTint.rgb;
            rgb = mix(rgb, dispersion, fresnel * 0.42);
            rgb += uHighlight.rgb * topSpecular;
            rgb += uAccent.rgb * max(bottomCaustic, 0.0);
            rgb += float3(frostNoise);

            // Crisp 1.5px refractive inner rim highlight on top/left vs cooler edge on bottom/right
            float rimMask = smoothstep(-2.4, -0.4, d) * (1.0 - smoothstep(-0.4, 0.5, d));
            float rimLight = clamp(0.65 - uv.y * 0.55, 0.15, 0.9);
            rgb = mix(rgb, uHighlight.rgb, rimMask * rimLight * 0.65 * uRefraction);

            float alpha = clamp(uTint.a + fresnel * 0.10 + topSpecular * 0.12, 0.0, 0.98);
            return half4(clamp(rgb, 0.0, 1.0), alpha);
        }
    """

    /**
     * Frutiger Aero "wet glass" horizon gloss shader:
     * crisp 48% upper specular curve + luminous aurora bottom reflection.
     */
    const val FRUTIGER_AERO_GLOSS_AGSL: String = """
        uniform float2 uResolution;
        uniform float4 uBase;
        uniform float4 uAccent;
        uniform float4 uHighlight;

        half4 main(float2 fragCoord) {
            float2 res = max(uResolution, float2(1.0, 1.0));
            float2 uv = fragCoord / res;
            float horizon = 0.46 + 0.05 * cos((uv.x - 0.5) * 3.14159);
            float upperGloss = (1.0 - smoothstep(horizon - 0.02, horizon + 0.015, uv.y)) * (0.34 - uv.y * 0.32);
            float bottomGlow = smoothstep(0.62, 1.0, uv.y) * (1.0 - abs(uv.x - 0.5) * 1.1) * 0.22;
            float3 rgb = uBase.rgb + uHighlight.rgb * max(upperGloss, 0.0) + uAccent.rgb * max(bottomGlow, 0.0);
            return half4(clamp(rgb, 0.0, 1.0), uBase.a);
        }
    """
}

/**
 * Applies a hardware frosted blur [RenderEffect] to a **backdrop-only** layer on Android 12+ (API 31+)
 * when [enabled] is true. Never attach directly to text-bearing nodes—apply only to background planes!
 */
fun Modifier.frostedBackdropBlur(
    radiusDp: Dp = 14.dp,
    enabled: Boolean = true,
): Modifier = if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
    graphicsLayer {
        val px = radiusDp.toPx().coerceAtLeast(1f)
        renderEffect = RenderEffect
            .createBlurEffect(px, px, Shader.TileMode.CLAMP)
            .asComposeRenderEffect()
    }
} else {
    this
}

/**
 * Renders a Liquid Glass refractive frosted panel surface using:
 * - Real AGSL [RuntimeShader] (`REFRACTIVE_GLASS_AGSL`) on Android 13+ (API 33+) when [glassEnabled] is true
 * - Multi-stop translucent frosted sheen + specular bevel rim on API 26–32 or when [glassEnabled] is false
 */
fun Modifier.liquidGlassSurface(
    tint: Color,
    accent: Color,
    highlight: Color,
    cornerRadius: Dp = 22.dp,
    isLight: Boolean = false,
    refractionStrength: Float = 1.0f,
    glassEnabled: Boolean = true,
    borderColor: Color = highlight,
): Modifier = drawWithCache {
    val radiusPx = cornerRadius.toPx()
    val corner = CornerRadius(radiusPx, radiusPx)

    val agslShader: RuntimeShader? = if (glassEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { RuntimeShader(LiquidGlassShaderSources.REFRACTIVE_GLASS_AGSL) }.getOrNull()
    } else {
        null
    }

    val fallbackFillBrush = Brush.verticalGradient(
        colorStops = arrayOf(
            0.0f to tint.copy(alpha = (tint.alpha + 0.06f).coerceAtMost(0.96f)),
            0.42f to tint,
            1.0f to tint.copy(alpha = (tint.alpha + 0.04f).coerceAtMost(0.95f)),
        ),
    )
    val specularCapBrush = Brush.verticalGradient(
        colorStops = arrayOf(
            0.0f to highlight.copy(alpha = if (isLight) 0.34f else 0.18f),
            0.35f to highlight.copy(alpha = if (isLight) 0.08f else 0.03f),
            1.0f to Color.Transparent,
        ),
    )

    onDrawBehind {
        if (agslShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            agslShader.setFloatUniform("uResolution", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
            agslShader.setFloatUniform("uCornerRadius", radiusPx)
            agslShader.setFloatUniform("uTint", tint.red, tint.green, tint.blue, tint.alpha)
            agslShader.setFloatUniform("uAccent", accent.red, accent.green, accent.blue, accent.alpha)
            agslShader.setFloatUniform("uHighlight", highlight.red, highlight.green, highlight.blue, highlight.alpha)
            agslShader.setFloatUniform("uRefraction", refractionStrength)
            agslShader.setFloatUniform("uIsLight", if (isLight) 1f else 0f)
            drawRoundRect(
                brush = ShaderBrush(agslShader),
                cornerRadius = corner,
            )
            // Outer crisp clamped hairline rim to anchor >= 3.0:1 contrast over panels and 3D scenes
            drawRoundRect(
                color = borderColor,
                cornerRadius = corner,
                style = Stroke(width = 1.dp.toPx()),
            )
        } else {
            drawRoundRect(
                brush = fallbackFillBrush,
                cornerRadius = corner,
            )
            drawRoundRect(
                brush = specularCapBrush,
                cornerRadius = corner,
            )
            drawRoundRect(
                color = borderColor,
                cornerRadius = corner,
                style = Stroke(width = 1.dp.toPx()),
            )
        }
    }
}

/**
 * Renders the iconic Frutiger Aero glossy "wet glass" horizon split (curved specular upper 48%
 * + luminous aurora bottom glow + crisp inner white glow border).
 */
fun Modifier.frutigerAeroGloss(
    base: Color,
    accent: Color,
    highlight: Color,
    cornerRadius: Dp = 14.dp,
    glassEnabled: Boolean = true,
): Modifier = drawWithCache {
    val radiusPx = cornerRadius.toPx()
    val corner = CornerRadius(radiusPx, radiusPx)
    val agslShader: RuntimeShader? = if (glassEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { RuntimeShader(LiquidGlassShaderSources.FRUTIGER_AERO_GLOSS_AGSL) }.getOrNull()
    } else {
        null
    }
    val upperGloss = Brush.verticalGradient(
        colorStops = arrayOf(
            0.0f to highlight.copy(alpha = 0.34f),
            0.47f to highlight.copy(alpha = 0.12f),
            0.49f to Color.Transparent,
            1.0f to accent.copy(alpha = 0.16f),
        ),
    )
    onDrawBehind {
        if (agslShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            agslShader.setFloatUniform("uResolution", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
            agslShader.setFloatUniform("uBase", base.red, base.green, base.blue, base.alpha)
            agslShader.setFloatUniform("uAccent", accent.red, accent.green, accent.blue, accent.alpha)
            agslShader.setFloatUniform("uHighlight", highlight.red, highlight.green, highlight.blue, highlight.alpha)
            drawRoundRect(brush = ShaderBrush(agslShader), cornerRadius = corner)
        } else {
            drawRoundRect(color = base, cornerRadius = corner)
            drawRoundRect(brush = upperGloss, cornerRadius = corner)
        }
        // Signature Aero inner glass highlight + subtle accent outer aura
        drawRoundRect(
            color = highlight.copy(alpha = 0.42f),
            topLeft = Offset(1.dp.toPx(), 1.dp.toPx()),
            size = Size(
                (size.width - 2.dp.toPx()).coerceAtLeast(0f),
                (size.height - 2.dp.toPx()).coerceAtLeast(0f),
            ),
            cornerRadius = CornerRadius((radiusPx - 1.dp.toPx()).coerceAtLeast(0f)),
            style = Stroke(width = 1.dp.toPx()),
        )
        drawRoundRect(
            color = accent.copy(alpha = 0.50f),
            cornerRadius = corner,
            style = Stroke(width = 1.dp.toPx()),
        )
    }
}

/**
 * Convenience [composed] overload for [frutigerAeroGloss] that resolves accent, highlight,
 * and [LocalGlassEffectsEnabled] from the active MaterialTheme.
 */
fun Modifier.frutigerAeroGloss(
    cornerRadius: Dp = 14.dp,
    tint: Color,
): Modifier = composed {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val glassEnabled = LocalGlassEffectsEnabled.current
    frutigerAeroGloss(
        base = tint,
        accent = cs.primary,
        highlight = if (lp.isLight) Color.White else cs.onSurface,
        cornerRadius = cornerRadius,
        glassEnabled = glassEnabled,
    )
}

/**
 * Renders classic Mac OS X Jaguar/Panther horizontal brushed pinstripe texture over [base].
 */
fun Modifier.macAquaPinstripe(
    base: Color,
    stripeColor: Color,
): Modifier = drawBehind {
    drawRect(color = base)
    val step = 3.dp.toPx().coerceAtLeast(3f)
    var y = 0f
    while (y < size.height) {
        drawLine(
            color = stripeColor.copy(alpha = 0.10f),
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = 1.dp.toPx().coerceAtLeast(1f),
        )
        y += step
    }
}

/**
 * Theme-aware convenience overload for [macAquaPinstripe] using the active surfaceContainerHigh
 * and onSurface tokens.
 */
fun Modifier.macAquaPinstripe(): Modifier = composed {
    val cs = MaterialTheme.colorScheme
    macAquaPinstripe(base = cs.surfaceContainerHigh, stripeColor = cs.onSurface)
}

/**
 * Renders an authentic Mac OS X Aqua liquid-gel capsule fill with top specular crescent
 * and bottom internal caustic sheen.
 */
fun Modifier.macAquaGel(
    base: Color,
    highlight: Color,
    cornerRadius: Dp = 999.dp,
): Modifier = drawBehind {
    val r = cornerRadius.toPx().coerceAtMost(minOf(size.width, size.height) * 0.5f)
    drawRoundRect(
        brush = Brush.verticalGradient(
            colorStops = arrayOf(
                0.0f to base.copy(alpha = 0.96f),
                0.55f to base,
                1.0f to base.copy(alpha = 0.88f),
            ),
        ),
        cornerRadius = CornerRadius(r, r),
    )
    // Upper gel crescent highlight
    val insetX = (size.width * 0.08f).coerceAtLeast(3f)
    val capH = (size.height * 0.44f).coerceAtLeast(4f)
    drawRoundRect(
        brush = Brush.verticalGradient(
            listOf(highlight.copy(alpha = 0.46f), highlight.copy(alpha = 0.04f)),
        ),
        topLeft = Offset(insetX, 1.5.dp.toPx()),
        size = Size((size.width - insetX * 2f).coerceAtLeast(0f), capH),
        cornerRadius = CornerRadius(capH * 0.5f, capH * 0.5f),
    )
    // Subtle bottom internal light bounce
    drawRoundRect(
        brush = Brush.verticalGradient(
            listOf(Color.Transparent, highlight.copy(alpha = 0.18f)),
            startY = size.height * 0.6f,
            endY = size.height,
        ),
        cornerRadius = CornerRadius(r, r),
    )
}

/**
 * Convenience overload for [macAquaGel] with a single [tint] color and crisp white specular highlight.
 */
fun Modifier.macAquaGel(
    tint: Color,
    cornerRadius: Dp = 999.dp,
): Modifier = macAquaGel(
    base = tint,
    highlight = Color.White,
    cornerRadius = cornerRadius,
)

/**
 * Authentic Windows 95 / 98 and Winamp Classic chiseled 3D double-bevel border.
 * When [sunken] is false: bright top/left edges, dark bottom/right edges (raised button/window).
 * When [sunken] is true: dark top/left edges, bright bottom/right edges (pressed button / inset well).
 */
fun Modifier.bevel3DFrame(
    sunken: Boolean = false,
    lightEdge: Color = Color.White.copy(alpha = 0.72f),
    darkEdge: Color = Color.Black.copy(alpha = 0.58f),
    innerLight: Color = Color.White.copy(alpha = 0.34f),
    innerDark: Color = Color.Black.copy(alpha = 0.28f),
    doubleBevel: Boolean = true,
    strokeWidth: Dp = 1.25.dp,
): Modifier = drawWithContent {
    drawContent()
    val stroke = strokeWidth.toPx()
    val topLeftOuter = if (sunken) darkEdge else lightEdge
    val bottomRightOuter = if (sunken) lightEdge else darkEdge
    val topLeftInner = if (sunken) innerDark else innerLight
    val bottomRightInner = if (sunken) innerLight else innerDark

    val w = size.width
    val h = size.height
    // Outer 1px bevel
    drawLine(topLeftOuter, Offset(0f, stroke / 2f), Offset(w, stroke / 2f), strokeWidth = stroke)
    drawLine(topLeftOuter, Offset(stroke / 2f, 0f), Offset(stroke / 2f, h), strokeWidth = stroke)
    drawLine(bottomRightOuter, Offset(0f, h - stroke / 2f), Offset(w, h - stroke / 2f), strokeWidth = stroke)
    drawLine(bottomRightOuter, Offset(w - stroke / 2f, 0f), Offset(w - stroke / 2f, h), strokeWidth = stroke)

    if (doubleBevel && w > stroke * 6f && h > stroke * 6f) {
        val o = stroke * 1.15f
        drawLine(topLeftInner, Offset(o, o + stroke / 2f), Offset(w - o, o + stroke / 2f), strokeWidth = stroke)
        drawLine(topLeftInner, Offset(o + stroke / 2f, o), Offset(o + stroke / 2f, h - o), strokeWidth = stroke)
        drawLine(bottomRightInner, Offset(o, h - o - stroke / 2f), Offset(w - o, h - o - stroke / 2f), strokeWidth = stroke)
        drawLine(bottomRightInner, Offset(w - o - stroke / 2f, o), Offset(w - o - stroke / 2f, h - o), strokeWidth = stroke)
    }
}

/**
 * Convenience overload for [bevel3DFrame] using [raised] polarity and bevel [thickness].
 */
fun Modifier.bevel3DFrame(
    raised: Boolean,
    thickness: Dp = 1.5.dp,
): Modifier = bevel3DFrame(
    sunken = !raised,
    doubleBevel = thickness >= 2.dp,
    strokeWidth = thickness.coerceAtMost(1.5.dp),
)

/**
 * Authentic 45-degree chamfered corner [GenericShape] used by Stargate Command panels and chips.
 */
@Suppress("ktlint:standard:function-naming")
fun ChamferedCornerShape(cut: Dp = 8.dp): GenericShape = GenericShape { size, _ ->
    val c = minOf(size.width, size.height) * 0.25f
    val cutPx = (cut.value * 2.5f).coerceAtMost(c)
    moveTo(cutPx, 0f)
    lineTo(size.width - cutPx, 0f)
    lineTo(size.width, cutPx)
    lineTo(size.width, size.height - cutPx)
    lineTo(size.width - cutPx, size.height)
    lineTo(cutPx, size.height)
    lineTo(0f, size.height - cutPx)
    lineTo(0f, cutPx)
    close()
}

/**
 * Draws Vault-Tec Pip-Boy corner L-bracket framing ticks around a panel or dialog.
 */
fun Modifier.pipBoyCornerBrackets(
    color: Color,
    armLength: Dp = 10.dp,
    strokeWidth: Dp = 2.dp,
): Modifier = drawWithContent {
    drawContent()
    val len = armLength.toPx().coerceAtMost(minOf(size.width, size.height) * 0.35f)
    val sw = strokeWidth.toPx()
    val half = sw / 2f
    val w = size.width
    val h = size.height
    // Top-left
    drawLine(color, Offset(half, half), Offset(len, half), sw)
    drawLine(color, Offset(half, half), Offset(half, len), sw)
    // Top-right
    drawLine(color, Offset(w - len, half), Offset(w - half, half), sw)
    drawLine(color, Offset(w - half, half), Offset(w - half, len), sw)
    // Bottom-left
    drawLine(color, Offset(half, h - half), Offset(len, h - half), sw)
    drawLine(color, Offset(half, h - len), Offset(half, h - half), sw)
    // Bottom-right
    drawLine(color, Offset(w - len, h - half), Offset(w - half, h - half), sw)
    drawLine(color, Offset(w - half, h - len), Offset(w - half, h - half), sw)
}

/**
 * Serene PlayStation PSP XMB undulating silk wave ribbon backdrop.
 * Gently animates when [animate] is true (respecting [LocalGlassEffectsEnabled] and
 * [rememberReducedMotionEnabled]) and draws a static luminous ribbon curve when animations
 * are paused or reduced motion is active.
 */
@Composable
fun XmbSilkWaveBackdrop(
    modifier: Modifier = Modifier,
    animate: Boolean = LocalGlassEffectsEnabled.current,
) {
    val cs = MaterialTheme.colorScheme
    val reducedMotion = rememberReducedMotionEnabled()
    val shouldAnimate =
        AccessibleControlsDefaults.shouldRunDecorativeAnimation(
            requested = animate,
            reducedMotion = reducedMotion,
        )
    val phase = if (shouldAnimate) {
        val transition = rememberInfiniteTransition(label = "xmb_wave")
        val anim by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 12_000, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "xmb_phase",
        )
        anim
    } else {
        0.65f
    }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .testTag("psp_xmb_wave_backdrop"),
    ) {
        val w = size.width
        val h = size.height
        if (w <= 1f || h <= 1f) return@Canvas

        // Rich atmospheric vertical backdrop sheen
        drawRect(
            brush = Brush.verticalGradient(
                listOf(
                    cs.background,
                    cs.surfaceContainerLow.copy(alpha = 0.82f),
                    cs.background,
                ),
            ),
        )

        val ribbons = listOf(
            Triple(0.32f, cs.primary.copy(alpha = 0.16f), 1.0f),
            Triple(0.46f, cs.secondary.copy(alpha = 0.13f), 1.35f),
            Triple(0.60f, cs.tertiary.copy(alpha = 0.10f), 0.78f),
        )
        val steps = 36
        ribbons.forEachIndexed { idx, (yCenterFrac, ribbonColor, freq) ->
            val path = Path()
            val bandHeight = h * (0.09f + idx * 0.02f)
            val baseY = h * yCenterFrac
            for (i in 0..steps) {
                val t = i.toFloat() / steps
                val x = t * w
                val wave = sin(t * PI * 2.0 * freq + phase + idx * 1.4).toFloat() * (h * 0.045f)
                val y = baseY + wave
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            for (i in steps downTo 0) {
                val t = i.toFloat() / steps
                val x = t * w
                val wave = sin(t * PI * 2.0 * freq + phase * 0.85f + idx * 1.4 + 0.9f).toFloat() * (h * 0.045f)
                val y = baseY + wave + bandHeight
                path.lineTo(x, y)
            }
            path.close()
            drawPath(path = path, color = ribbonColor)

            // Crisp luminous silk top crest hairline
            val crest = Path()
            for (i in 0..steps) {
                val t = i.toFloat() / steps
                val x = t * w
                val wave = sin(t * PI * 2.0 * freq + phase + idx * 1.4).toFloat() * (h * 0.045f)
                val y = baseY + wave
                if (i == 0) crest.moveTo(x, y) else crest.lineTo(x, y)
            }
            drawPath(
                path = crest,
                color = ribbonColor.copy(alpha = (ribbonColor.alpha * 2.4f).coerceAtMost(0.45f)),
                style = Stroke(width = 1.25.dp.toPx(), cap = StrokeCap.Round),
            )
        }
    }
}

/**
 * Iconic Winamp 8-band segmented LED spectrum equalizer bar readout.
 * Uses theme semantic `ok` (bottom), `warn` (mid), and `error` (peak) colors so it stays
 * 100% palette-orthogonal and contrast-safe. Respects [rememberReducedMotionEnabled] by
 * freezing on its static bar pattern when reduced motion is active.
 */
@Composable
fun WinampEqVisualizer(
    modifier: Modifier = Modifier,
    active: Boolean = true,
    bars: Int = 8,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val reducedMotion = rememberReducedMotionEnabled()
    val shouldAnimate =
        AccessibleControlsDefaults.shouldRunDecorativeAnimation(
            requested = active,
            reducedMotion = reducedMotion,
        )
    val tick = if (shouldAnimate) {
        val transition = rememberInfiniteTransition(label = "winamp_eq")
        val anim by transition.animateFloat(
            initialValue = 0f,
            targetValue = (2.0 * PI).toFloat(),
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2_400, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "eq_phase",
        )
        anim
    } else {
        0.5f
    }
    val baseWeights = remember { floatArrayOf(0.85f, 0.95f, 0.72f, 0.90f, 0.68f, 0.82f, 0.58f, 0.76f) }
    val bandCount = bars.coerceIn(3, 12)

    Canvas(
        modifier = modifier.testTag("winamp_eq_visualizer"),
    ) {
        val bands = bandCount
        val segments = 6
        val gapX = 2.dp.toPx()
        val gapY = 1.5.dp.toPx()
        val barW = ((size.width - gapX * (bands - 1)) / bands).coerceAtLeast(2f)
        val segH = ((size.height - gapY * (segments - 1)) / segments).coerceAtLeast(1.5f)

        for (b in 0 until bands) {
            val weight = baseWeights[b % baseWeights.size]
            val wave = abs(sin(tick * (1.1f + b * 0.23f) + b * 0.9f))
            val level = ((0.22f + wave * 0.78f) * weight).coerceIn(0.16f, 1f)
            val litCount = (level * segments).toInt().coerceIn(1, segments)
            val left = b * (barW + gapX)

            for (s in 0 until segments) {
                val top = size.height - (s + 1) * segH - s * gapY
                val segColor = when {
                    s >= segments - 1 -> cs.error
                    s >= segments - 3 -> lp.warn
                    else -> lp.ok
                }
                drawRect(
                    color = if (s < litCount) segColor else cs.outlineVariant.copy(alpha = 0.22f),
                    topLeft = Offset(left, top),
                    size = Size(barW, segH),
                )
            }
        }
    }
}

/**
 * Classic Mac OS X Aqua left-aligned translucent traffic-light window gel dots
 * derived purely from semantic `error`, `warn`, and `ok` theme tokens.
 */
@Composable
fun MacAquaTrafficLights(
    modifier: Modifier = Modifier,
    onClose: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val dots = listOf(
        Triple(cs.error, "Close window", onClose),
        Triple(lp.warn, "Minimize window", null),
        Triple(lp.ok, "Zoom window", null),
    )
    Row(
        modifier = modifier.testTag("mac_aqua_traffic_lights"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        dots.forEach { (color, desc, action) ->
            val dotMod = Modifier
                .size(12.dp)
                .clip(CircleShape)
                .macAquaGel(base = color, highlight = Color.White, cornerRadius = 6.dp)
                .then(
                    if (action != null) {
                        Modifier
                            .clickable(role = Role.Button, onClick = action)
                            .semantics { contentDescription = desc }
                    } else {
                        Modifier
                    },
                )
            Box(modifier = dotMod)
        }
    }
}

/**
 * Convenience composable modifier helper for applying Liquid Glass refractive surface
 * using the active [MaterialTheme.colorScheme] and [LocalGlassEffectsEnabled].
 */
fun Modifier.themedLiquidGlass(
    cornerRadius: Dp = 22.dp,
    alpha: Float = 0.80f,
    refractionStrength: Float = 1.0f,
): Modifier = composed {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val glassEnabled = LocalGlassEffectsEnabled.current
    liquidGlassSurface(
        tint = cs.surfaceContainerHigh.copy(alpha = alpha),
        accent = cs.primary,
        highlight = if (lp.isLight) Color.White else cs.onSurface,
        cornerRadius = cornerRadius,
        isLight = lp.isLight,
        refractionStrength = refractionStrength,
        glassEnabled = glassEnabled,
        borderColor = cs.outlineVariant,
    )
}
