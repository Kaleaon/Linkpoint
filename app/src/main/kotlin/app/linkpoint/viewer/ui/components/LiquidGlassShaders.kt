package app.linkpoint.viewer.ui.components

import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LocalDecorativeMotionAllowed
import app.linkpoint.viewer.theme.LocalGlassEffectsEnabled
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointColorScheme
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
    bottomCornerRadius: Dp = cornerRadius,
): Modifier = drawWithCache {
    val topRadiusPx = cornerRadius.toPx()
    val bottomRadiusPx = bottomCornerRadius.toPx()
    val topCorner = CornerRadius(topRadiusPx, topRadiusPx)
    val hasAsymmetricCorners = bottomRadiusPx != topRadiusPx
    val asymmetricPath = if (hasAsymmetricCorners) {
        asymmetricRoundRectPath(
            size = size,
            topRadiusPx = topRadiusPx,
            bottomRadiusPx = bottomRadiusPx,
        )
    } else {
        null
    }

    val agslShader: RuntimeShader? = if (glassEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { RuntimeShader(LiquidGlassShaderSources.REFRACTIVE_GLASS_AGSL) }.getOrNull()
    } else {
        null
    }

    val fallbackFillBrush = liquidGlassFallbackFillBrush(tint)
    val specularCapBrush = liquidGlassSpecularCapBrush(highlight, isLight)

    onDrawBehind {
        drawLiquidGlassSurface(
            agslShader = agslShader,
            tint = tint,
            accent = accent,
            highlight = highlight,
            topRadiusPx = topRadiusPx,
            topCorner = topCorner,
            asymmetricPath = asymmetricPath,
            isLight = isLight,
            refractionStrength = refractionStrength,
            borderColor = borderColor,
            fallbackFillBrush = fallbackFillBrush,
            specularCapBrush = specularCapBrush,
        )
    }
}

private fun asymmetricRoundRectPath(
    size: Size,
    topRadiusPx: Float,
    bottomRadiusPx: Float,
    insetPx: Float = 0f,
): Path {
    val topCorner = CornerRadius((topRadiusPx - insetPx).coerceAtLeast(0f))
    val bottomCorner = CornerRadius((bottomRadiusPx - insetPx).coerceAtLeast(0f))
    return Path().apply {
        addRoundRect(
            RoundRect(
                left = insetPx,
                top = insetPx,
                right = (size.width - insetPx).coerceAtLeast(insetPx),
                bottom = (size.height - insetPx).coerceAtLeast(insetPx),
                topLeftCornerRadius = topCorner,
                topRightCornerRadius = topCorner,
                bottomRightCornerRadius = bottomCorner,
                bottomLeftCornerRadius = bottomCorner,
            ),
        )
    }
}

private fun liquidGlassFallbackFillBrush(tint: Color): Brush = Brush.verticalGradient(
    colorStops = arrayOf(
        0.0f to tint.copy(alpha = (tint.alpha + 0.06f).coerceAtMost(0.96f)),
        0.42f to tint,
        1.0f to tint.copy(alpha = (tint.alpha + 0.04f).coerceAtMost(0.95f)),
    ),
)

private fun liquidGlassSpecularCapBrush(
    highlight: Color,
    isLight: Boolean,
): Brush = Brush.verticalGradient(
    colorStops = arrayOf(
        0.0f to highlight.copy(alpha = if (isLight) 0.34f else 0.18f),
        0.35f to highlight.copy(alpha = if (isLight) 0.08f else 0.03f),
        1.0f to Color.Transparent,
    ),
)

private fun DrawScope.drawLiquidGlassSurface(
    agslShader: RuntimeShader?,
    tint: Color,
    accent: Color,
    highlight: Color,
    topRadiusPx: Float,
    topCorner: CornerRadius,
    asymmetricPath: Path?,
    isLight: Boolean,
    refractionStrength: Float,
    borderColor: Color,
    fallbackFillBrush: Brush,
    specularCapBrush: Brush,
) {
    val rimStroke = Stroke(width = 1.dp.toPx())
    // RuntimeShader throws on software canvases (Robolectric draw, bitmap
    // capture, HW acceleration off); fall back to the frosted brushes there.
    if (agslShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        drawContext.canvas.nativeCanvas.isHardwareAccelerated
    ) {
        agslShader.setFloatUniform("uResolution", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
        agslShader.setFloatUniform("uCornerRadius", topRadiusPx)
        agslShader.setFloatUniform("uTint", tint.red, tint.green, tint.blue, tint.alpha)
        agslShader.setFloatUniform("uAccent", accent.red, accent.green, accent.blue, accent.alpha)
        agslShader.setFloatUniform("uHighlight", highlight.red, highlight.green, highlight.blue, highlight.alpha)
        agslShader.setFloatUniform("uRefraction", refractionStrength)
        agslShader.setFloatUniform("uIsLight", if (isLight) 1f else 0f)
        val shaderBrush = ShaderBrush(agslShader)
        if (asymmetricPath != null) {
            drawPath(path = asymmetricPath, brush = shaderBrush)
            // Outer crisp clamped hairline rim to anchor >= 3.0:1 contrast over panels and 3D scenes
            drawPath(path = asymmetricPath, color = borderColor, style = rimStroke)
        } else {
            drawRoundRect(
                brush = shaderBrush,
                cornerRadius = topCorner,
            )
            // Outer crisp clamped hairline rim to anchor >= 3.0:1 contrast over panels and 3D scenes
            drawRoundRect(
                color = borderColor,
                cornerRadius = topCorner,
                style = rimStroke,
            )
        }
    } else if (asymmetricPath != null) {
        drawPath(path = asymmetricPath, brush = fallbackFillBrush)
        drawPath(path = asymmetricPath, brush = specularCapBrush)
        drawPath(path = asymmetricPath, color = borderColor, style = rimStroke)
    } else {
        drawRoundRect(
            brush = fallbackFillBrush,
            cornerRadius = topCorner,
        )
        drawRoundRect(
            brush = specularCapBrush,
            cornerRadius = topCorner,
        )
        drawRoundRect(
            color = borderColor,
            cornerRadius = topCorner,
            style = rimStroke,
        )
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
    bottomCornerRadius: Dp = cornerRadius,
): Modifier = drawWithCache {
    val topRadiusPx = cornerRadius.toPx()
    val bottomRadiusPx = bottomCornerRadius.toPx()
    val topCorner = CornerRadius(topRadiusPx, topRadiusPx)
    val insetPx = 1.dp.toPx()
    val hasAsymmetricCorners = bottomRadiusPx != topRadiusPx
    val outerPath = if (hasAsymmetricCorners) {
        asymmetricRoundRectPath(
            size = size,
            topRadiusPx = topRadiusPx,
            bottomRadiusPx = bottomRadiusPx,
        )
    } else {
        null
    }
    val innerPath = if (hasAsymmetricCorners) {
        asymmetricRoundRectPath(
            size = size,
            topRadiusPx = topRadiusPx,
            bottomRadiusPx = bottomRadiusPx,
            insetPx = insetPx,
        )
    } else {
        null
    }
    val agslShader: RuntimeShader? = if (glassEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        runCatching { RuntimeShader(LiquidGlassShaderSources.FRUTIGER_AERO_GLOSS_AGSL) }.getOrNull()
    } else {
        null
    }
    val upperGloss = frutigerAeroUpperGlossBrush(accent, highlight)
    onDrawBehind {
        drawFrutigerAeroGloss(
            agslShader = agslShader,
            base = base,
            accent = accent,
            highlight = highlight,
            topRadiusPx = topRadiusPx,
            topCorner = topCorner,
            insetPx = insetPx,
            outerPath = outerPath,
            innerPath = innerPath,
            upperGloss = upperGloss,
        )
    }
}

private fun frutigerAeroUpperGlossBrush(
    accent: Color,
    highlight: Color,
): Brush = Brush.verticalGradient(
    colorStops = arrayOf(
        0.0f to highlight.copy(alpha = 0.34f),
        0.47f to highlight.copy(alpha = 0.12f),
        0.49f to Color.Transparent,
        1.0f to accent.copy(alpha = 0.16f),
    ),
)

private fun DrawScope.drawFrutigerAeroGloss(
    agslShader: RuntimeShader?,
    base: Color,
    accent: Color,
    highlight: Color,
    topRadiusPx: Float,
    topCorner: CornerRadius,
    insetPx: Float,
    outerPath: Path?,
    innerPath: Path?,
    upperGloss: Brush,
) {
    val rimStroke = Stroke(width = insetPx)
    if (agslShader != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
        drawContext.canvas.nativeCanvas.isHardwareAccelerated
    ) {
        agslShader.setFloatUniform("uResolution", size.width.coerceAtLeast(1f), size.height.coerceAtLeast(1f))
        agslShader.setFloatUniform("uBase", base.red, base.green, base.blue, base.alpha)
        agslShader.setFloatUniform("uAccent", accent.red, accent.green, accent.blue, accent.alpha)
        agslShader.setFloatUniform("uHighlight", highlight.red, highlight.green, highlight.blue, highlight.alpha)
        val shaderBrush = ShaderBrush(agslShader)
        if (outerPath != null) {
            drawPath(path = outerPath, brush = shaderBrush)
        } else {
            drawRoundRect(brush = shaderBrush, cornerRadius = topCorner)
        }
    } else if (outerPath != null) {
        drawPath(path = outerPath, color = base)
        drawPath(path = outerPath, brush = upperGloss)
    } else {
        drawRoundRect(color = base, cornerRadius = topCorner)
        drawRoundRect(brush = upperGloss, cornerRadius = topCorner)
    }
    // Signature Aero inner glass highlight + subtle accent outer aura
    if (outerPath != null && innerPath != null) {
        drawPath(
            path = innerPath,
            color = highlight.copy(alpha = 0.42f),
            style = rimStroke,
        )
        drawPath(
            path = outerPath,
            color = accent.copy(alpha = 0.50f),
            style = rimStroke,
        )
    } else {
        drawRoundRect(
            color = highlight.copy(alpha = 0.42f),
            topLeft = Offset(insetPx, insetPx),
            size = Size(
                (size.width - 2f * insetPx).coerceAtLeast(0f),
                (size.height - 2f * insetPx).coerceAtLeast(0f),
            ),
            cornerRadius = CornerRadius((topRadiusPx - insetPx).coerceAtLeast(0f)),
            style = rimStroke,
        )
        drawRoundRect(
            color = accent.copy(alpha = 0.50f),
            cornerRadius = topCorner,
            style = rimStroke,
        )
    }
}

/**
 * Theme-aware `Modifier.Node` overload for [frutigerAeroGloss] that resolves accent, highlight,
 * and [LocalGlassEffectsEnabled] from the active theme in the draw phase.
 */
fun Modifier.frutigerAeroGloss(
    cornerRadius: Dp = 14.dp,
    tint: Color,
    bottomCornerRadius: Dp = cornerRadius,
): Modifier = this then ThemedFrutigerAeroGlossElement(
    cornerRadius = cornerRadius,
    tint = tint,
    bottomCornerRadius = bottomCornerRadius,
)

private data class ThemedFrutigerAeroGlossElement(
    val cornerRadius: Dp,
    val tint: Color,
    val bottomCornerRadius: Dp,
) : ModifierNodeElement<ThemedFrutigerAeroGlossNode>() {

    override fun create(): ThemedFrutigerAeroGlossNode = ThemedFrutigerAeroGlossNode(
        cornerRadius = cornerRadius,
        tint = tint,
        bottomCornerRadius = bottomCornerRadius,
    )

    override fun update(node: ThemedFrutigerAeroGlossNode) {
        node.update(
            cornerRadius = cornerRadius,
            tint = tint,
            bottomCornerRadius = bottomCornerRadius,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "frutigerAeroGloss"
        properties["cornerRadius"] = cornerRadius
        properties["tint"] = tint
        properties["bottomCornerRadius"] = bottomCornerRadius
    }
}

private class ThemedFrutigerAeroGlossNode(
    private var cornerRadius: Dp,
    private var tint: Color,
    private var bottomCornerRadius: Dp,
) : Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {

    private var cachedAgslShader: RuntimeShader? = null
    private var shaderInitialized: Boolean = false
    private var cachedUpperGloss: Brush? = null
    private var cachedAccent: Color = Color.Unspecified
    private var cachedHighlight: Color = Color.Unspecified
    private var cachedPathSize: Size = Size.Unspecified
    private var cachedTopRadiusPx: Float = Float.NaN
    private var cachedBottomRadiusPx: Float = Float.NaN
    private var cachedInsetPx: Float = Float.NaN
    private var cachedOuterPath: Path? = null
    private var cachedInnerPath: Path? = null

    fun update(
        cornerRadius: Dp,
        tint: Color,
        bottomCornerRadius: Dp,
    ) {
        val changed = this.cornerRadius != cornerRadius ||
            this.tint != tint ||
            this.bottomCornerRadius != bottomCornerRadius
        this.cornerRadius = cornerRadius
        this.tint = tint
        this.bottomCornerRadius = bottomCornerRadius
        if (changed && isAttached) {
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        val cs = currentValueOf(LocalLinkpointColorScheme)
        val lp = currentValueOf(LocalLinkpoint)
        val glassEnabled = currentValueOf(LocalGlassEffectsEnabled)
        val accent = cs.primary
        val highlight = lp.specularHighlight
        val topRadiusPx = cornerRadius.toPx()
        val bottomRadiusPx = bottomCornerRadius.toPx()
        val topCorner = CornerRadius(topRadiusPx, topRadiusPx)
        val insetPx = 1.dp.toPx()
        val hasAsymmetricCorners = bottomRadiusPx != topRadiusPx

        val (outerPath, innerPath) = if (hasAsymmetricCorners) {
            if (cachedOuterPath == null ||
                cachedInnerPath == null ||
                cachedPathSize != size ||
                cachedTopRadiusPx != topRadiusPx ||
                cachedBottomRadiusPx != bottomRadiusPx ||
                cachedInsetPx != insetPx
            ) {
                cachedOuterPath = asymmetricRoundRectPath(
                    size = size,
                    topRadiusPx = topRadiusPx,
                    bottomRadiusPx = bottomRadiusPx,
                )
                cachedInnerPath = asymmetricRoundRectPath(
                    size = size,
                    topRadiusPx = topRadiusPx,
                    bottomRadiusPx = bottomRadiusPx,
                    insetPx = insetPx,
                )
                cachedPathSize = size
                cachedTopRadiusPx = topRadiusPx
                cachedBottomRadiusPx = bottomRadiusPx
                cachedInsetPx = insetPx
            }
            cachedOuterPath to cachedInnerPath
        } else {
            null to null
        }

        val agslShader = if (glassEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!shaderInitialized) {
                cachedAgslShader = runCatching { RuntimeShader(LiquidGlassShaderSources.FRUTIGER_AERO_GLOSS_AGSL) }.getOrNull()
                shaderInitialized = true
            }
            cachedAgslShader
        } else {
            null
        }

        val upperGloss = if (cachedUpperGloss == null || cachedAccent != accent || cachedHighlight != highlight) {
            frutigerAeroUpperGlossBrush(accent, highlight).also {
                cachedUpperGloss = it
                cachedAccent = accent
                cachedHighlight = highlight
            }
        } else {
            cachedUpperGloss!!
        }

        drawFrutigerAeroGloss(
            agslShader = agslShader,
            base = tint,
            accent = accent,
            highlight = highlight,
            topRadiusPx = topRadiusPx,
            topCorner = topCorner,
            insetPx = insetPx,
            outerPath = outerPath,
            innerPath = innerPath,
            upperGloss = upperGloss,
        )
        drawContent()
    }
}

/**
 * Renders classic Mac OS X Jaguar/Panther horizontal brushed pinstripe texture over [base].
 */
fun Modifier.macAquaPinstripe(
    base: Color,
    stripeColor: Color,
): Modifier = drawBehind {
    drawMacAquaPinstripe(base = base, stripeColor = stripeColor)
}

private fun DrawScope.drawMacAquaPinstripe(
    base: Color,
    stripeColor: Color,
) {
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
fun Modifier.macAquaPinstripe(): Modifier = this then ThemedMacAquaPinstripeElement

private data object ThemedMacAquaPinstripeElement : ModifierNodeElement<ThemedMacAquaPinstripeNode>() {

    override fun create(): ThemedMacAquaPinstripeNode = ThemedMacAquaPinstripeNode()

    override fun update(node: ThemedMacAquaPinstripeNode) = Unit

    override fun InspectorInfo.inspectableProperties() {
        name = "macAquaPinstripe"
    }
}

private class ThemedMacAquaPinstripeNode :
    Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {

    override fun ContentDrawScope.draw() {
        val cs = currentValueOf(LocalLinkpointColorScheme)
        drawMacAquaPinstripe(base = cs.surfaceContainerHigh, stripeColor = cs.onSurface)
        drawContent()
    }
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
    drawMacAquaGel(base = base, highlight = highlight, cornerRadius = cornerRadius)
}

private fun DrawScope.drawMacAquaGel(
    base: Color,
    highlight: Color,
    cornerRadius: Dp,
) {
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
 * Convenience overload for [macAquaGel] with a single [tint] color and semantic specular highlight.
 */
fun Modifier.macAquaGel(
    tint: Color,
    cornerRadius: Dp = 999.dp,
): Modifier = this then ThemedMacAquaGelElement(
    tint = tint,
    cornerRadius = cornerRadius,
)

private data class ThemedMacAquaGelElement(
    val tint: Color,
    val cornerRadius: Dp,
) : ModifierNodeElement<ThemedMacAquaGelNode>() {

    override fun create(): ThemedMacAquaGelNode = ThemedMacAquaGelNode(
        tint = tint,
        cornerRadius = cornerRadius,
    )

    override fun update(node: ThemedMacAquaGelNode) {
        node.update(
            tint = tint,
            cornerRadius = cornerRadius,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "macAquaGel"
        properties["tint"] = tint
        properties["cornerRadius"] = cornerRadius
    }
}

private class ThemedMacAquaGelNode(
    private var tint: Color,
    private var cornerRadius: Dp,
) : Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {

    fun update(
        tint: Color,
        cornerRadius: Dp,
    ) {
        val changed = this.tint != tint || this.cornerRadius != cornerRadius
        this.tint = tint
        this.cornerRadius = cornerRadius
        if (changed && isAttached) {
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        val lp = currentValueOf(LocalLinkpoint)
        drawMacAquaGel(
            base = tint,
            highlight = lp.specularHighlight,
            cornerRadius = cornerRadius,
        )
        drawContent()
    }
}

/**
 * Authentic Windows 95 / 98 and Winamp Classic chiseled 3D double-bevel border.
 * When [sunken] is false: bright top/left edges, dark bottom/right edges (raised button/window).
 * When [sunken] is true: dark top/left edges, bright bottom/right edges (pressed button / inset well).
 */
fun Modifier.bevel3DFrame(
    sunken: Boolean = false,
    lightEdge: Color? = null,
    darkEdge: Color? = null,
    innerLight: Color? = null,
    innerDark: Color? = null,
    doubleBevel: Boolean = true,
    strokeWidth: Dp = 1.25.dp,
): Modifier = this then Bevel3DFrameElement(
    sunken = sunken,
    lightEdge = lightEdge,
    darkEdge = darkEdge,
    innerLight = innerLight,
    innerDark = innerDark,
    doubleBevel = doubleBevel,
    strokeWidth = strokeWidth,
)

private data class Bevel3DFrameElement(
    val sunken: Boolean,
    val lightEdge: Color?,
    val darkEdge: Color?,
    val innerLight: Color?,
    val innerDark: Color?,
    val doubleBevel: Boolean,
    val strokeWidth: Dp,
) : ModifierNodeElement<Bevel3DFrameNode>() {

    override fun create(): Bevel3DFrameNode = Bevel3DFrameNode(
        sunken = sunken,
        lightEdge = lightEdge,
        darkEdge = darkEdge,
        innerLight = innerLight,
        innerDark = innerDark,
        doubleBevel = doubleBevel,
        strokeWidth = strokeWidth,
    )

    override fun update(node: Bevel3DFrameNode) {
        node.update(
            sunken = sunken,
            lightEdge = lightEdge,
            darkEdge = darkEdge,
            innerLight = innerLight,
            innerDark = innerDark,
            doubleBevel = doubleBevel,
            strokeWidth = strokeWidth,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "bevel3DFrame"
        properties["sunken"] = sunken
        properties["lightEdge"] = lightEdge
        properties["darkEdge"] = darkEdge
        properties["innerLight"] = innerLight
        properties["innerDark"] = innerDark
        properties["doubleBevel"] = doubleBevel
        properties["strokeWidth"] = strokeWidth
    }
}

private class Bevel3DFrameNode(
    private var sunken: Boolean,
    private var lightEdge: Color?,
    private var darkEdge: Color?,
    private var innerLight: Color?,
    private var innerDark: Color?,
    private var doubleBevel: Boolean,
    private var strokeWidth: Dp,
) : Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {

    fun update(
        sunken: Boolean,
        lightEdge: Color?,
        darkEdge: Color?,
        innerLight: Color?,
        innerDark: Color?,
        doubleBevel: Boolean,
        strokeWidth: Dp,
    ) {
        val changed = this.sunken != sunken ||
            this.lightEdge != lightEdge ||
            this.darkEdge != darkEdge ||
            this.innerLight != innerLight ||
            this.innerDark != innerDark ||
            this.doubleBevel != doubleBevel ||
            this.strokeWidth != strokeWidth
        this.sunken = sunken
        this.lightEdge = lightEdge
        this.darkEdge = darkEdge
        this.innerLight = innerLight
        this.innerDark = innerDark
        this.doubleBevel = doubleBevel
        this.strokeWidth = strokeWidth
        if (changed && isAttached) {
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        val lp = currentValueOf(LocalLinkpoint)
        val cs = currentValueOf(LocalLinkpointColorScheme)
        val resolvedLightEdge = lightEdge ?: lp.specularHighlight.copy(alpha = 0.72f)
        val resolvedDarkEdge = darkEdge ?: cs.scrim.copy(alpha = 0.58f)
        val resolvedInnerLight = innerLight ?: lp.specularHighlight.copy(alpha = 0.34f)
        val resolvedInnerDark = innerDark ?: cs.scrim.copy(alpha = 0.28f)
        val stroke = strokeWidth.toPx()
        val topLeftOuter = if (sunken) resolvedDarkEdge else resolvedLightEdge
        val bottomRightOuter = if (sunken) resolvedLightEdge else resolvedDarkEdge
        val topLeftInner = if (sunken) resolvedInnerDark else resolvedInnerLight
        val bottomRightInner = if (sunken) resolvedInnerLight else resolvedInnerDark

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
 * Authentic 45-degree chamfered corner [Shape] used by Stargate Command panels and chips.
 */
@Immutable
data class ChamferedCornerShape(val cut: Dp = 8.dp) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val c = minOf(size.width, size.height) * 0.25f
        val cutPx = density.run { cut.toPx() }.coerceAtLeast(0f).coerceAtMost(c)
        val path = Path().apply {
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
        return Outline.Generic(path)
    }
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
    val decorativeMotionAllowed = LocalDecorativeMotionAllowed.current
    val shouldAnimate =
        AccessibleControlsDefaults.shouldRunDecorativeAnimation(
            requested = animate,
            reducedMotion = reducedMotion,
            decorativeMotionAllowed = decorativeMotionAllowed,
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
    val backdropBrush = remember(cs.background, cs.surfaceContainerLow) {
        Brush.verticalGradient(
            listOf(
                cs.background,
                cs.surfaceContainerLow.copy(alpha = 0.82f),
                cs.background,
            ),
        )
    }
    val ribbons = remember(cs.primary, cs.secondary, cs.tertiary) {
        listOf(
            Triple(0.32f, cs.primary.copy(alpha = 0.16f), 1.0f),
            Triple(0.46f, cs.secondary.copy(alpha = 0.13f), 1.35f),
            Triple(0.60f, cs.tertiary.copy(alpha = 0.10f), 0.78f),
        )
    }
    val ribbonPaths = remember { List(3) { Path() } }
    val crestPaths = remember { List(3) { Path() } }

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .testTag("psp_xmb_wave_backdrop"),
    ) {
        val w = size.width
        val h = size.height
        if (w <= 1f || h <= 1f) return@Canvas

        // Rich atmospheric vertical backdrop sheen
        drawRect(brush = backdropBrush)

        val steps = 36
        val crestStroke = Stroke(width = 1.25.dp.toPx(), cap = StrokeCap.Round)
        ribbons.forEachIndexed { idx, (yCenterFrac, ribbonColor, freq) ->
            val path = ribbonPaths[idx]
            path.rewind()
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
            val crest = crestPaths[idx]
            crest.rewind()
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
                style = crestStroke,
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
    val decorativeMotionAllowed = LocalDecorativeMotionAllowed.current
    val shouldAnimate =
        AccessibleControlsDefaults.shouldRunDecorativeAnimation(
            requested = active,
            reducedMotion = reducedMotion,
            decorativeMotionAllowed = decorativeMotionAllowed,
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
 * Classic Mac OS X Aqua left-aligned decorative translucent traffic-light window gel dots
 * derived purely from semantic `error`, `warn`, and `ok` theme tokens.
 */
@Composable
fun MacAquaTrafficLights(
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val dotColors = listOf(cs.error, lp.warn, lp.ok)
    Row(
        modifier = modifier.testTag("mac_aqua_traffic_lights"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        dotColors.forEach { color ->
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .macAquaGel(base = color, highlight = lp.specularHighlight, cornerRadius = 6.dp),
            )
        }
    }
}

/**
 * Theme-aware `Modifier.Node` helper for applying Liquid Glass refractive surface
 * using the active theme colors and [LocalGlassEffectsEnabled] in the draw phase.
 */
fun Modifier.themedLiquidGlass(
    cornerRadius: Dp = 22.dp,
    alpha: Float = 0.80f,
    refractionStrength: Float = 1.0f,
    bottomCornerRadius: Dp = cornerRadius,
    borderColor: Color? = null,
): Modifier = this then ThemedLiquidGlassElement(
    cornerRadius = cornerRadius,
    alpha = alpha,
    refractionStrength = refractionStrength,
    bottomCornerRadius = bottomCornerRadius,
    borderColor = borderColor,
)

private data class ThemedLiquidGlassElement(
    val cornerRadius: Dp,
    val alpha: Float,
    val refractionStrength: Float,
    val bottomCornerRadius: Dp,
    val borderColor: Color?,
) : ModifierNodeElement<ThemedLiquidGlassNode>() {

    override fun create(): ThemedLiquidGlassNode = ThemedLiquidGlassNode(
        cornerRadius = cornerRadius,
        alpha = alpha,
        refractionStrength = refractionStrength,
        bottomCornerRadius = bottomCornerRadius,
        borderColor = borderColor,
    )

    override fun update(node: ThemedLiquidGlassNode) {
        node.update(
            cornerRadius = cornerRadius,
            alpha = alpha,
            refractionStrength = refractionStrength,
            bottomCornerRadius = bottomCornerRadius,
            borderColor = borderColor,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "themedLiquidGlass"
        properties["cornerRadius"] = cornerRadius
        properties["alpha"] = alpha
        properties["refractionStrength"] = refractionStrength
        properties["bottomCornerRadius"] = bottomCornerRadius
        properties["borderColor"] = borderColor
    }
}

private class ThemedLiquidGlassNode(
    private var cornerRadius: Dp,
    private var alpha: Float,
    private var refractionStrength: Float,
    private var bottomCornerRadius: Dp,
    private var borderColor: Color?,
) : Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {

    private var cachedAgslShader: RuntimeShader? = null
    private var shaderInitialized: Boolean = false
    private var cachedFallbackFillBrush: Brush? = null
    private var cachedFallbackTint: Color = Color.Unspecified
    private var cachedSpecularCapBrush: Brush? = null
    private var cachedSpecularHighlight: Color = Color.Unspecified
    private var cachedSpecularIsLight: Boolean = false
    private var cachedPathSize: Size = Size.Unspecified
    private var cachedTopRadiusPx: Float = Float.NaN
    private var cachedBottomRadiusPx: Float = Float.NaN
    private var cachedAsymmetricPath: Path? = null

    fun update(
        cornerRadius: Dp,
        alpha: Float,
        refractionStrength: Float,
        bottomCornerRadius: Dp,
        borderColor: Color?,
    ) {
        val changed = this.cornerRadius != cornerRadius ||
            this.alpha != alpha ||
            this.refractionStrength != refractionStrength ||
            this.bottomCornerRadius != bottomCornerRadius ||
            this.borderColor != borderColor
        this.cornerRadius = cornerRadius
        this.alpha = alpha
        this.refractionStrength = refractionStrength
        this.bottomCornerRadius = bottomCornerRadius
        this.borderColor = borderColor
        if (changed && isAttached) {
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        val cs = currentValueOf(LocalLinkpointColorScheme)
        val lp = currentValueOf(LocalLinkpoint)
        val glassEnabled = currentValueOf(LocalGlassEffectsEnabled)
        val tint = cs.surfaceContainerHigh.copy(alpha = alpha)
        val highlight = lp.specularHighlight
        val isLight = lp.isLight
        val resolvedBorderColor = borderColor ?: ColorContrast.ensureMinContrast(
            fg = cs.outlineVariant,
            bg = cs.surfaceContainerHigh.copy(alpha = 1f),
            minRatio = ColorContrast.WCAG_AA_CHROME,
        )
        val topRadiusPx = cornerRadius.toPx()
        val bottomRadiusPx = bottomCornerRadius.toPx()
        val topCorner = CornerRadius(topRadiusPx, topRadiusPx)
        val asymmetricPath = if (bottomRadiusPx != topRadiusPx) {
            if (cachedAsymmetricPath == null ||
                cachedPathSize != size ||
                cachedTopRadiusPx != topRadiusPx ||
                cachedBottomRadiusPx != bottomRadiusPx
            ) {
                cachedAsymmetricPath = asymmetricRoundRectPath(
                    size = size,
                    topRadiusPx = topRadiusPx,
                    bottomRadiusPx = bottomRadiusPx,
                )
                cachedPathSize = size
                cachedTopRadiusPx = topRadiusPx
                cachedBottomRadiusPx = bottomRadiusPx
            }
            cachedAsymmetricPath
        } else {
            null
        }

        val agslShader = if (glassEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (!shaderInitialized) {
                cachedAgslShader = runCatching { RuntimeShader(LiquidGlassShaderSources.REFRACTIVE_GLASS_AGSL) }.getOrNull()
                shaderInitialized = true
            }
            cachedAgslShader
        } else {
            null
        }

        val fallbackFillBrush = if (cachedFallbackFillBrush == null || cachedFallbackTint != tint) {
            liquidGlassFallbackFillBrush(tint).also {
                cachedFallbackFillBrush = it
                cachedFallbackTint = tint
            }
        } else {
            cachedFallbackFillBrush!!
        }

        val specularCapBrush = if (cachedSpecularCapBrush == null ||
            cachedSpecularHighlight != highlight ||
            cachedSpecularIsLight != isLight
        ) {
            liquidGlassSpecularCapBrush(highlight, isLight).also {
                cachedSpecularCapBrush = it
                cachedSpecularHighlight = highlight
                cachedSpecularIsLight = isLight
            }
        } else {
            cachedSpecularCapBrush!!
        }

        drawLiquidGlassSurface(
            agslShader = agslShader,
            tint = tint,
            accent = cs.primary,
            highlight = highlight,
            topRadiusPx = topRadiusPx,
            topCorner = topCorner,
            asymmetricPath = asymmetricPath,
            isLight = isLight,
            refractionStrength = refractionStrength,
            borderColor = resolvedBorderColor,
            fallbackFillBrush = fallbackFillBrush,
            specularCapBrush = specularCapBrush,
        )
        drawContent()
    }
}
