package app.linkpoint.viewer.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Inbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant

/** Canonical visual and semantic variants for [LinkpointStateBlock], matching `StateBlock.jsx`. */
enum class StateBlockKind {
    EMPTY,
    LOADING,
    ERROR,
    OFFLINE,

    /** C.17: retained figures past their live window — distinct from empty/error/loading. */
    STALE,
}

/** Shared defaults and pure helpers for [LinkpointStateBlock] and skeleton primitives. */
object StatePrimitivesDefaults {
    val MIN_CTA_TOUCH_TARGET: Dp = 48.dp
    const val SHIMMER_MIN_ALPHA: Float = 0.32f
    const val SHIMMER_MAX_ALPHA: Float = 0.78f
    const val SHIMMER_DURATION_MS: Int = 1_050

    fun defaultIcon(kind: StateBlockKind): ImageVector = when (kind) {
        StateBlockKind.EMPTY -> Icons.Filled.Inbox
        StateBlockKind.LOADING -> Icons.Filled.HourglassEmpty
        StateBlockKind.ERROR -> Icons.Filled.ErrorOutline
        StateBlockKind.OFFLINE -> Icons.Filled.CloudOff
        StateBlockKind.STALE -> Icons.Filled.History
    }

    fun liveRegionMode(kind: StateBlockKind): LiveRegionMode = when (kind) {
        StateBlockKind.ERROR -> LiveRegionMode.Assertive
        StateBlockKind.EMPTY, StateBlockKind.LOADING, StateBlockKind.OFFLINE, StateBlockKind.STALE -> LiveRegionMode.Polite
    }

    fun clampProgress(progress: Float?): Float? = progress?.coerceIn(0f, 1f)
}

/**
 * Shared empty, loading, error, and offline state container adapting to all six Linkpoint
 * layout packs and WCAG AA contrast tokens (`buildLinkpointColorScheme`).
 */
@Composable
fun LinkpointStateBlock(
    message: String,
    modifier: Modifier = Modifier,
    kind: StateBlockKind = StateBlockKind.EMPTY,
    title: String? = null,
    icon: ImageVector = StatePrimitivesDefaults.defaultIcon(kind),
    progress: Float? = null,
    diagnosticLog: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val look = LocalLinkpointLook.current

    val accentColor: Color = when (kind) {
        StateBlockKind.EMPTY -> cs.primary
        StateBlockKind.LOADING -> cs.primary
        StateBlockKind.ERROR -> cs.error
        StateBlockKind.OFFLINE -> lp.warn
        // C.17: stale is muted — never ok/live colour.
        StateBlockKind.STALE -> cs.onSurfaceVariant
    }
    val containerColor: Color? = when (kind) {
        StateBlockKind.ERROR -> cs.errorContainer.copy(alpha = 0.28f)
        else -> null
    }
    val borderStroke: BorderStroke? = if (kind == StateBlockKind.ERROR && look.cardBorder != null) {
        BorderStroke(
            width = look.controlBorderWidth,
            color = cs.error.copy(alpha = 0.45f),
        )
    } else {
        null
    }
    val accentBarColor: Color? = when (kind) {
        StateBlockKind.ERROR -> cs.error
        StateBlockKind.OFFLINE -> lp.warn
        StateBlockKind.STALE -> cs.onSurfaceVariant
        StateBlockKind.EMPTY, StateBlockKind.LOADING -> null
    }
    val clampedProgress = StatePrimitivesDefaults.clampProgress(progress)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        ThemedCard(
            containerColor = containerColor,
            contentColor = if (kind == StateBlockKind.ERROR) cs.onSurface else null,
            border = borderStroke,
            useDefaultBorder = kind != StateBlockKind.ERROR,
            accentBarColor = accentBarColor,
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 520.dp)
                .testTag("linkpoint_state_block_${kind.name.lowercase()}"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (kind == StateBlockKind.LOADING && clampedProgress == null) {
                    CrystalLoader(
                        size = 40.dp,
                        variant = CrystalLoaderVariant.Block,
                        bounded = false,
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(look.badgeShape)
                            .background(accentColor.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = accentColor,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }

                if (!title.isNullOrBlank()) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                        textAlign = TextAlign.Center,
                    )
                }

                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = if (kind == StateBlockKind.ERROR) {
                        Modifier.linkpointAssertiveAlert()
                    } else {
                        Modifier.linkpointPoliteStatus()
                    },
                )

                if (clampedProgress != null) {
                    ThemedLinearTrack(
                        progress = clampedProgress,
                        fillColor = accentColor,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp),
                    )
                }

                if (!diagnosticLog.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(look.tileShape)
                            .background(cs.surfaceContainerLowest)
                            .border(look.controlBorderWidth, cs.outlineVariant, look.tileShape),
                    ) {
                        Text(
                            text = diagnosticLog,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontFamily = FontFamily.Monospace,
                            ),
                            color = cs.onSurfaceVariant,
                            modifier = Modifier.padding(10.dp),
                        )
                    }
                }

                if ((!actionLabel.isNullOrBlank() && onAction != null) ||
                    (!secondaryActionLabel.isNullOrBlank() && onSecondaryAction != null)
                ) {
                    ThemedFlowActionRow(
                        horizontalSpacing = 8.dp,
                        verticalSpacing = 8.dp,
                    ) {
                        if (!actionLabel.isNullOrBlank() && onAction != null) {
                            ThemedButton(
                                onClick = onAction,
                                modifier = Modifier
                                    .defaultMinSize(
                                        minWidth = StatePrimitivesDefaults.MIN_CTA_TOUCH_TARGET,
                                        minHeight = StatePrimitivesDefaults.MIN_CTA_TOUCH_TARGET,
                                    )
                                    .testTag("linkpoint_state_block_primary_cta"),
                                variant = ThemedButtonVariant.PRIMARY,
                            ) {
                                Text(actionLabel)
                            }
                        }
                        if (!secondaryActionLabel.isNullOrBlank() && onSecondaryAction != null) {
                            ThemedButton(
                                onClick = onSecondaryAction,
                                modifier = Modifier
                                    .defaultMinSize(
                                        minWidth = StatePrimitivesDefaults.MIN_CTA_TOUCH_TARGET,
                                        minHeight = StatePrimitivesDefaults.MIN_CTA_TOUCH_TARGET,
                                    )
                                    .testTag("linkpoint_state_block_secondary_cta"),
                                variant = ThemedButtonVariant.OUTLINED,
                            ) {
                                Text(secondaryActionLabel)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberSkeletonShimmerAlpha(): Float {
    if (rememberReducedMotionEnabled()) {
        return (StatePrimitivesDefaults.SHIMMER_MIN_ALPHA + StatePrimitivesDefaults.SHIMMER_MAX_ALPHA) / 2f
    }
    val transition = rememberInfiniteTransition(label = "linkpoint_skeleton_shimmer")
    val alpha by transition.animateFloat(
        initialValue = StatePrimitivesDefaults.SHIMMER_MIN_ALPHA,
        targetValue = StatePrimitivesDefaults.SHIMMER_MAX_ALPHA,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = StatePrimitivesDefaults.SHIMMER_DURATION_MS,
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "linkpoint_skeleton_alpha",
    )
    return alpha
}

@Composable
private fun SkeletonBar(
    widthFraction: Float,
    height: Dp,
    shimmerAlpha: Float,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    Box(
        modifier = modifier
            .fillMaxWidth(widthFraction.coerceIn(0.05f, 1f))
            .height(height)
            .clip(look.progressTrackShape)
            .background(cs.surfaceContainerHighest.copy(alpha = shimmerAlpha)),
    )
}

/**
 * Themed shimmer skeleton for list/search results with polite TalkBack live-region announcements.
 */
@Composable
fun SkeletonCardList(
    modifier: Modifier = Modifier,
    count: Int = 3,
    contentDescription: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val fallback = stringResource(R.string.loading_state_default)
    val resolved = LinkpointLoadingStateDefaults.resolveContentDescription(
        contentDescription = contentDescription,
        label = null,
        fallbackDescription = fallback,
    )
    val shimmerAlpha = rememberSkeletonShimmerAlpha()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .linkpointLoadingStatusSemantics(resolved)
            .testTag("skeleton_card_list"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        repeat(count.coerceAtLeast(1)) { index ->
            ThemedCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(look.badgeShape)
                            .background(cs.surfaceContainerHighest.copy(alpha = shimmerAlpha)),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SkeletonBar(
                            widthFraction = if (index % 2 == 0) 0.62f else 0.74f,
                            height = 14.dp,
                            shimmerAlpha = shimmerAlpha,
                        )
                        SkeletonBar(
                            widthFraction = if (index % 2 == 0) 0.42f else 0.52f,
                            height = 10.dp,
                            shimmerAlpha = shimmerAlpha * 0.85f,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Themed shimmer skeleton for hierarchical tree views (inventory, folders, region layers)
 * with polite TalkBack live-region announcements.
 */
@Composable
fun SkeletonTree(
    modifier: Modifier = Modifier,
    rows: Int = 5,
    contentDescription: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    val fallback = stringResource(R.string.loading_state_default)
    val resolved = LinkpointLoadingStateDefaults.resolveContentDescription(
        contentDescription = contentDescription,
        label = null,
        fallbackDescription = fallback,
    )
    val shimmerAlpha = rememberSkeletonShimmerAlpha()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .linkpointLoadingStatusSemantics(resolved)
            .testTag("skeleton_tree"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        repeat(rows.coerceAtLeast(1)) { idx ->
            val indentDp = when (idx % 3) {
                0 -> 0.dp
                1 -> 18.dp
                else -> 36.dp
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = indentDp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(16.dp)
                        .clip(MaterialTheme.shapes.extraSmall)
                        .background(cs.surfaceContainerHighest.copy(alpha = shimmerAlpha)),
                )
                SkeletonBar(
                    widthFraction = when (idx % 3) {
                        0 -> 0.55f
                        1 -> 0.48f
                        else -> 0.64f
                    },
                    height = 12.dp,
                    shimmerAlpha = shimmerAlpha,
                )
            }
        }
    }
}

/**
 * Themed shimmer skeleton for detail panels, previews, and media cards with polite TalkBack
 * live-region announcements.
 */
@Composable
fun SkeletonDetail(
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val fallback = stringResource(R.string.loading_state_default)
    val resolved = LinkpointLoadingStateDefaults.resolveContentDescription(
        contentDescription = contentDescription,
        label = null,
        fallbackDescription = fallback,
    )
    val shimmerAlpha = rememberSkeletonShimmerAlpha()

    ThemedCard(
        modifier = modifier
            .fillMaxWidth()
            .linkpointLoadingStatusSemantics(resolved)
            .testTag("skeleton_detail"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SkeletonBar(widthFraction = 0.52f, height = 16.dp, shimmerAlpha = shimmerAlpha)
            SkeletonBar(widthFraction = 0.92f, height = 11.dp, shimmerAlpha = shimmerAlpha * 0.9f)
            SkeletonBar(widthFraction = 0.78f, height = 11.dp, shimmerAlpha = shimmerAlpha * 0.85f)
            Spacer(Modifier.height(2.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(28.dp)
                        .clip(look.tileShape)
                        .background(cs.surfaceContainerHighest.copy(alpha = shimmerAlpha)),
                )
                Spacer(Modifier.width(4.dp))
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(28.dp)
                        .clip(look.tileShape)
                        .background(cs.surfaceContainerHighest.copy(alpha = shimmerAlpha * 0.85f)),
                )
            }
        }
    }
}
