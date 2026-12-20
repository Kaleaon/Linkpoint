package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.theme.LocalLinkpointLook

internal const val SAFE_LIST_SLOT_LEADING = "safe_list_leading"
internal const val SAFE_LIST_SLOT_CONTENT = "safe_list_content"
internal const val SAFE_LIST_SLOT_TRAILING = "safe_list_trailing"

/**
 * Width-safe [MeasurePolicy] for list rows with optional leading and trailing slots.
 *
 * Unlike Material3's `ListItemMeasurePolicy` (which can pass a negative subtracted width into
 * `TextStringSimpleNode.minIntrinsicHeight` and throw `IllegalArgumentException` when leading +
 * trailing + horizontal padding exceed `constraints.maxWidth`), this policy clamps every slot's
 * remaining width budget to `>= 0` before constructing [Constraints].
 */
internal class SafeListItemMeasurePolicy(
    private val horizontalPadding: Dp = 16.dp,
    private val verticalPadding: Dp = 10.dp,
    private val itemSpacing: Dp = 12.dp,
    private val minHeight: Dp = 56.dp,
) : MeasurePolicy {

    override fun MeasureScope.measure(
        measurables: List<Measurable>,
        constraints: Constraints,
    ): MeasureResult {
        val hPadPx = horizontalPadding.roundToPx().coerceAtLeast(0)
        val vPadPx = verticalPadding.roundToPx().coerceAtLeast(0)
        val spacingPx = itemSpacing.roundToPx().coerceAtLeast(0)
        val minHeightPx = minHeight.roundToPx().coerceAtLeast(0)

        val leadingMeasurable = measurables.firstOrNull { it.layoutId == SAFE_LIST_SLOT_LEADING }
        val contentMeasurable = measurables.firstOrNull { it.layoutId == SAFE_LIST_SLOT_CONTENT }
        val trailingMeasurable = measurables.firstOrNull { it.layoutId == SAFE_LIST_SLOT_TRAILING }

        val childMaxHeight = if (constraints.hasBoundedHeight) {
            (constraints.maxHeight - vPadPx * 2).coerceAtLeast(0)
        } else {
            Constraints.Infinity
        }

        val availableWidth = if (constraints.hasBoundedWidth) {
            (constraints.maxWidth - hPadPx * 2).coerceAtLeast(0)
        } else {
            Constraints.Infinity
        }

        val leadingPlaceable = leadingMeasurable?.measure(
            Constraints(
                minWidth = 0,
                maxWidth = availableWidth,
                minHeight = 0,
                maxHeight = childMaxHeight,
            ),
        )
        val leadingOccupied = if (leadingPlaceable != null) {
            leadingPlaceable.width + spacingPx
        } else {
            0
        }

        val trailingMaxWidth = if (availableWidth == Constraints.Infinity) {
            Constraints.Infinity
        } else {
            (availableWidth - leadingOccupied).coerceAtLeast(0)
        }
        val trailingPlaceable = trailingMeasurable?.measure(
            Constraints(
                minWidth = 0,
                maxWidth = trailingMaxWidth,
                minHeight = 0,
                maxHeight = childMaxHeight,
            ),
        )
        val trailingOccupied = if (trailingPlaceable != null) {
            trailingPlaceable.width + spacingPx
        } else {
            0
        }

        val contentMaxWidth = if (availableWidth == Constraints.Infinity) {
            Constraints.Infinity
        } else {
            (availableWidth - leadingOccupied - trailingOccupied).coerceAtLeast(0)
        }
        val contentPlaceable = contentMeasurable?.measure(
            Constraints(
                minWidth = 0,
                maxWidth = contentMaxWidth,
                minHeight = 0,
                maxHeight = childMaxHeight,
            ),
        )

        val contentWidth = contentPlaceable?.width ?: 0
        val intrinsicTotalWidth = hPadPx * 2 + leadingOccupied + contentWidth + trailingOccupied
        val layoutWidth = if (constraints.hasBoundedWidth) {
            constraints.maxWidth.coerceIn(constraints.minWidth, constraints.maxWidth)
        } else {
            intrinsicTotalWidth.coerceAtLeast(constraints.minWidth)
        }

        val tallestChild = maxOf(
            leadingPlaceable?.height ?: 0,
            contentPlaceable?.height ?: 0,
            trailingPlaceable?.height ?: 0,
        )
        val desiredHeight = maxOf(minHeightPx, tallestChild + vPadPx * 2)
        val layoutHeight = desiredHeight.coerceIn(
            constraints.minHeight,
            constraints.maxHeight.coerceAtLeast(constraints.minHeight),
        )

        return layout(layoutWidth, layoutHeight) {
            var currentX = hPadPx
            if (leadingPlaceable != null) {
                val y = ((layoutHeight - leadingPlaceable.height) / 2).coerceAtLeast(0)
                leadingPlaceable.placeRelative(currentX, y)
                currentX += leadingPlaceable.width + spacingPx
            }
            if (contentPlaceable != null) {
                val y = ((layoutHeight - contentPlaceable.height) / 2).coerceAtLeast(0)
                contentPlaceable.placeRelative(currentX, y)
            }
            if (trailingPlaceable != null) {
                val trailingX = (layoutWidth - hPadPx - trailingPlaceable.width).coerceAtLeast(0)
                val y = ((layoutHeight - trailingPlaceable.height) / 2).coerceAtLeast(0)
                trailingPlaceable.placeRelative(trailingX, y)
            }
        }
    }
}

/**
 * Drop-in, width-safe replacement for Material3 `ListItem` that never throws
 * `IllegalArgumentException` under narrow widths, large font scales, or wide trailing controls.
 *
 * For rows with multiple action controls (e.g., Friends, Radar, Objects), pass a horizontally
 * scrollable action row in [bottomContent] so headline/supporting text always gets full row width.
 */
@Composable
fun SafeListItem(
    headlineContent: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    supportingContent: (@Composable () -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    trailingContent: (@Composable () -> Unit)? = null,
    bottomContent: (@Composable () -> Unit)? = null,
    containerColor: Color = Color.Transparent,
    contentColor: Color = MaterialTheme.colorScheme.onSurface,
    horizontalPadding: Dp = LocalLinkpointLook.current.densityTokens.controlHorizontalPadding,
    verticalPadding: Dp = LocalLinkpointLook.current.densityTokens.rowVerticalPadding,
    itemSpacing: Dp = LocalLinkpointLook.current.densityTokens.listSpacing,
    minHeight: Dp = 56.dp,
) {
    val measurePolicy = remember(horizontalPadding, verticalPadding, itemSpacing, minHeight) {
        SafeListItemMeasurePolicy(
            horizontalPadding = horizontalPadding,
            verticalPadding = verticalPadding,
            itemSpacing = itemSpacing,
            minHeight = minHeight,
        )
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Layout(
                modifier = Modifier.fillMaxWidth(),
                measurePolicy = measurePolicy,
                content = {
                    if (leadingContent != null) {
                        Box(
                            modifier = Modifier.layoutId(SAFE_LIST_SLOT_LEADING),
                            contentAlignment = Alignment.Center,
                        ) {
                            leadingContent()
                        }
                    }
                    Column(
                        modifier = Modifier.layoutId(SAFE_LIST_SLOT_CONTENT),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        ProvideTextStyle(MaterialTheme.typography.bodyLarge) {
                            headlineContent()
                        }
                        if (supportingContent != null) {
                            CompositionLocalProvider(
                                LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant,
                            ) {
                                ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
                                    supportingContent()
                                }
                            }
                        }
                    }
                    if (trailingContent != null) {
                        Box(
                            modifier = Modifier.layoutId(SAFE_LIST_SLOT_TRAILING),
                            contentAlignment = Alignment.CenterEnd,
                        ) {
                            trailingContent()
                        }
                    }
                },
            )
            if (bottomContent != null) {
                bottomContent()
            }
        }
    }
}
