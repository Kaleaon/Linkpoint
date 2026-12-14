package app.linkpoint.viewer.theme

import androidx.compose.foundation.IndicationNodeFactory
import androidx.compose.foundation.interaction.FocusInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.material3.ripple
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DelegatableNode
import androidx.compose.ui.node.DelegatingNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Default primary focus ring stroke width (WCAG 2.2 SC 2.4.13 / Linkpoint layout standard). */
val DEFAULT_FOCUS_RING_WIDTH: Dp = 2.dp

/** Default contrasting separation halo width on each side of the primary focus ring. */
val DEFAULT_FOCUS_HALO_WIDTH: Dp = 1.dp

/**
 * Per-control shape override for [LinkpointFocusIndication].
 *
 * Provided as [ResolvedLook.tileShape] by [LinkpointTheme] and overridden by controls with
 * specialized shapes (pill buttons, chips, segmented tabs, circular icon buttons, cards). When
 * `null`, [LinkpointFocusIndication] falls back to `LocalLinkpointLook.current.tileShape`.
 */
val LocalFocusRingShape = compositionLocalOf<Shape?> { null }

/**
 * Computes an inset [Outline] shrunk by [insetPx] on all sides so that a centered stroke of width
 * `insetPx * 2f` stays strictly inside `[0, size.width] x [0, size.height]`.
 *
 * Returns `null` when [size] is too small to inset safely (callers should fall back to drawing
 * on the un-inset outline).
 */
internal fun computeInsetFocusOutline(
    shape: Shape,
    size: Size,
    layoutDirection: LayoutDirection,
    density: Density,
    insetPx: Float,
): Pair<Outline, Boolean>? {
    val insetWidth = size.width - insetPx * 2f
    val insetHeight = size.height - insetPx * 2f
    if (insetWidth <= 0f || insetHeight <= 0f) return null

    return when (val baseOutline = shape.createOutline(size, layoutDirection, density)) {
        is Outline.Rectangle -> {
            val rect = baseOutline.rect
            val insetRect = Rect(
                left = rect.left + insetPx,
                top = rect.top + insetPx,
                right = rect.right - insetPx,
                bottom = rect.bottom - insetPx,
            )
            Outline.Rectangle(insetRect) to false
        }

        is Outline.Rounded -> {
            val rr = baseOutline.roundRect
            val insetRoundRect = RoundRect(
                left = rr.left + insetPx,
                top = rr.top + insetPx,
                right = rr.right - insetPx,
                bottom = rr.bottom - insetPx,
                topLeftCornerRadius = rr.topLeftCornerRadius.shrinkBy(insetPx),
                topRightCornerRadius = rr.topRightCornerRadius.shrinkBy(insetPx),
                bottomRightCornerRadius = rr.bottomRightCornerRadius.shrinkBy(insetPx),
                bottomLeftCornerRadius = rr.bottomLeftCornerRadius.shrinkBy(insetPx),
            )
            Outline.Rounded(insetRoundRect) to false
        }

        is Outline.Generic -> {
            val shrunkOutline = shape.createOutline(
                size = Size(insetWidth, insetHeight),
                layoutDirection = layoutDirection,
                density = density,
            )
            shrunkOutline to true
        }
    }
}

private fun CornerRadius.shrinkBy(insetPx: Float): CornerRadius = CornerRadius(
    x = (x - insetPx).coerceAtLeast(0f),
    y = (y - insetPx).coerceAtLeast(0f),
)

/**
 * Draws a WCAG 2.2 SC 2.4.7 / SC 1.4.11 / SC 2.4.13 two-color focus indicator ([ringWidth] primary
 * ring backed by a [haloWidth] contrasting halo on both sides) inset by half the total stroke width
 * so the outer halo never clips when a container calls `clip()` before `clickable()`, `selectable()`,
 * or `toggleable()`.
 */
fun DrawScope.drawInsetFocusRing(
    shape: Shape,
    ringColor: Color,
    haloColor: Color,
    ringWidth: Dp = DEFAULT_FOCUS_RING_WIDTH,
    haloWidth: Dp = DEFAULT_FOCUS_HALO_WIDTH,
) {
    val ringPx = ringWidth.toPx()
    val haloPx = haloWidth.toPx()
    val haloStrokePx = ringPx + haloPx * 2f
    val insetPx = haloStrokePx / 2f

    val computed = computeInsetFocusOutline(
        shape = shape,
        size = size,
        layoutDirection = layoutDirection,
        density = this,
        insetPx = insetPx,
    )

    if (computed == null) {
        val fallbackOutline = shape.createOutline(size, layoutDirection, this)
        drawOutline(
            outline = fallbackOutline,
            color = haloColor,
            style = Stroke(width = haloStrokePx),
        )
        drawOutline(
            outline = fallbackOutline,
            color = ringColor,
            style = Stroke(width = ringPx),
        )
        return
    }

    val (outline, needsTranslation) = computed
    if (needsTranslation) {
        translate(left = insetPx, top = insetPx) {
            drawOutline(
                outline = outline,
                color = haloColor,
                style = Stroke(width = haloStrokePx),
            )
            drawOutline(
                outline = outline,
                color = ringColor,
                style = Stroke(width = ringPx),
            )
        }
    } else {
        drawOutline(
            outline = outline,
            color = haloColor,
            style = Stroke(width = haloStrokePx),
        )
        drawOutline(
            outline = outline,
            color = ringColor,
            style = Stroke(width = ringPx),
        )
    }
}

/**
 * Global Compose Foundation [IndicationNodeFactory] installed into `LocalIndication` by
 * [LinkpointTheme].
 *
 * Delegates pointer ripples to Material 3 [ripple] while drawing a contrast-verified inset
 * two-color focus ring ([ResolvedLook.focusRingColor] + [ResolvedLook.focusRingHaloColor]) when
 * [FocusInteraction.Focus] is active on the control's [InteractionSource].
 */
@Immutable
class LinkpointFocusIndication(
    private val rippleFactory: IndicationNodeFactory = ripple(),
    private val ringWidth: Dp = DEFAULT_FOCUS_RING_WIDTH,
    private val haloWidth: Dp = DEFAULT_FOCUS_HALO_WIDTH,
) : IndicationNodeFactory {

    override fun create(interactionSource: InteractionSource): DelegatableNode = LinkpointFocusIndicationNode(
        interactionSource = interactionSource,
        rippleFactory = rippleFactory,
        ringWidth = ringWidth,
        haloWidth = haloWidth,
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is LinkpointFocusIndication) return false
        return rippleFactory == other.rippleFactory &&
            ringWidth == other.ringWidth &&
            haloWidth == other.haloWidth
    }

    override fun hashCode(): Int {
        var result = rippleFactory.hashCode()
        result = 31 * result + ringWidth.hashCode()
        result = 31 * result + haloWidth.hashCode()
        return result
    }
}

private class LinkpointFocusIndicationNode(
    interactionSource: InteractionSource,
    rippleFactory: IndicationNodeFactory,
    ringWidth: Dp,
    haloWidth: Dp,
) : DelegatingNode() {
    init {
        val _ = delegate(
            LinkpointFocusRingNode(
                interactionSource = interactionSource,
                shapeOverride = null,
                ringWidth = ringWidth,
                haloWidth = haloWidth,
            ),
        )
        val _ = delegate(rippleFactory.create(interactionSource))
    }
}

/**
 * `Modifier.Node`-based focus-ring-only indicator for Material 3 wrappers (`Button`, `FilterChip`,
 * `AssistChip`, clickable `Surface`, `NavigationRailItem`, `NavigationBarItem`) that manage their
 * own ripple indication internally and therefore do not read `LocalIndication`.
 *
 * Adds zero `Modifier.composed` allocations per frame and reads [LocalLinkpointLook] and
 * [LocalFocusRingShape] in the draw phase.
 */
fun Modifier.linkpointFocusRingIndicator(
    interactionSource: InteractionSource,
    shape: Shape? = null,
    ringWidth: Dp = DEFAULT_FOCUS_RING_WIDTH,
    haloWidth: Dp = DEFAULT_FOCUS_HALO_WIDTH,
): Modifier = this then LinkpointFocusRingElement(
    interactionSource = interactionSource,
    shapeOverride = shape,
    ringWidth = ringWidth,
    haloWidth = haloWidth,
)

private data class LinkpointFocusRingElement(
    val interactionSource: InteractionSource,
    val shapeOverride: Shape?,
    val ringWidth: Dp,
    val haloWidth: Dp,
) : ModifierNodeElement<LinkpointFocusRingNode>() {

    override fun create(): LinkpointFocusRingNode = LinkpointFocusRingNode(
        interactionSource = interactionSource,
        shapeOverride = shapeOverride,
        ringWidth = ringWidth,
        haloWidth = haloWidth,
    )

    override fun update(node: LinkpointFocusRingNode) {
        node.update(
            interactionSource = interactionSource,
            shapeOverride = shapeOverride,
            ringWidth = ringWidth,
            haloWidth = haloWidth,
        )
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "linkpointFocusRingIndicator"
        properties["interactionSource"] = interactionSource
        properties["shape"] = shapeOverride
        properties["ringWidth"] = ringWidth
        properties["haloWidth"] = haloWidth
    }
}

internal class LinkpointFocusRingNode(
    private var interactionSource: InteractionSource,
    private var shapeOverride: Shape?,
    private var ringWidth: Dp,
    private var haloWidth: Dp,
) : Modifier.Node(),
    DrawModifierNode,
    CompositionLocalConsumerModifierNode {

    private var isFocused: Boolean = false
    private var focusJob: Job? = null

    override fun onAttach() {
        startCollectingFocus()
    }

    override fun onDetach() {
        focusJob?.cancel()
        focusJob = null
        isFocused = false
    }

    fun update(
        interactionSource: InteractionSource,
        shapeOverride: Shape?,
        ringWidth: Dp,
        haloWidth: Dp,
    ) {
        val sourceChanged = this.interactionSource != interactionSource
        val visualChanged = this.shapeOverride != shapeOverride ||
            this.ringWidth != ringWidth ||
            this.haloWidth != haloWidth

        this.interactionSource = interactionSource
        this.shapeOverride = shapeOverride
        this.ringWidth = ringWidth
        this.haloWidth = haloWidth

        if (sourceChanged && isAttached) {
            focusJob?.cancel()
            if (isFocused) {
                isFocused = false
                invalidateDraw()
            }
            startCollectingFocus()
        } else if (visualChanged && isAttached) {
            invalidateDraw()
        }
    }

    private fun startCollectingFocus() {
        val source = interactionSource
        focusJob = coroutineScope.launch {
            var focusCount = 0
            source.interactions.collect { interaction ->
                when (interaction) {
                    is FocusInteraction.Focus -> focusCount++
                    is FocusInteraction.Unfocus -> focusCount = (focusCount - 1).coerceAtLeast(0)
                }
                val focusedNow = focusCount > 0
                if (isFocused != focusedNow) {
                    isFocused = focusedNow
                    invalidateDraw()
                }
            }
        }
    }

    override fun ContentDrawScope.draw() {
        drawContent()
        if (isFocused) {
            val look = currentValueOf(LocalLinkpointLook)
            val resolvedShape = shapeOverride ?: currentValueOf(LocalFocusRingShape) ?: look.tileShape
            drawInsetFocusRing(
                shape = resolvedShape,
                ringColor = look.focusRingColor,
                haloColor = look.focusRingHaloColor,
                ringWidth = ringWidth,
                haloWidth = haloWidth,
            )
        }
    }
}
