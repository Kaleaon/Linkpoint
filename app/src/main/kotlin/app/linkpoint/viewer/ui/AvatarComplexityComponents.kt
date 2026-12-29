package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.linkpoint.core.scene.AvatarComplexityReport
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.ColorContrast
import app.linkpoint.viewer.theme.LocalLinkpointLook
import java.text.NumberFormat
import java.util.Locale

private const val COMPLEXITY_BADGE_TINT_ALPHA = 0.15f

internal data class AvatarComplexityColors(
    val badgeAccent: Color,
    val badgeContainerColor: Color,
    val effectiveBadgeBackground: Color,
    val badgeBorderColor: Color,
    val badgeTextColor: Color,
    val ceilingMarkerColor: Color,
)

/**
 * Resolves WCAG 2.2 Level AA contrast-safe colors for the self avatar complexity badge
 * (`>= 4.5:1` text, `>= 3.0:1` border against both [containerSurface] and the composited
 * badge background) and overrun ceiling marker (`>= 3.0:1`, opaque, against [badgeAccent]).
 */
internal fun resolveAvatarComplexityColors(
    colorScheme: ColorScheme,
    isAboveLimit: Boolean,
    containerSurface: Color = colorScheme.surfaceContainer,
): AvatarComplexityColors {
    val badgeAccent = if (isAboveLimit) colorScheme.secondary else colorScheme.primary
    val preferredOnAccent = if (isAboveLimit) colorScheme.onSecondary else colorScheme.onPrimary
    val badgeContainerColor = badgeAccent.copy(alpha = COMPLEXITY_BADGE_TINT_ALPHA)
    val effectiveBadgeBackground = ColorContrast.blend(
        a = containerSurface,
        b = badgeAccent,
        fraction = COMPLEXITY_BADGE_TINT_ALPHA,
    )
    val badgeTextColor = ColorContrast.ensureMinContrast(
        fg = badgeAccent,
        bg = effectiveBadgeBackground,
        minRatio = ColorContrast.WCAG_AA_TEXT,
    )
    val badgeBorderColor = ColorContrast.ensureMinContrastAgainstBoth(
        fg = badgeAccent,
        bg1 = containerSurface,
        bg2 = effectiveBadgeBackground,
        minRatio = ColorContrast.WCAG_AA_CHROME,
    )
    val ceilingMarkerColor = ColorContrast.bestOnColor(
        container = badgeAccent,
        preferred = preferredOnAccent,
        alternate = colorScheme.surface,
        minRatio = ColorContrast.WCAG_AA_CHROME,
    )
    return AvatarComplexityColors(
        badgeAccent = badgeAccent,
        badgeContainerColor = badgeContainerColor,
        effectiveBadgeBackground = effectiveBadgeBackground,
        badgeBorderColor = badgeBorderColor,
        badgeTextColor = badgeTextColor,
        ceilingMarkerColor = ceilingMarkerColor,
    )
}

internal fun formatArcInteger(
    value: Int,
    locale: Locale = Locale.getDefault(),
): String = NumberFormat.getIntegerInstance(locale).format(value)

internal fun isHeavyAttachmentComplexity(
    score: Int,
    maxAvatarComplexity: Int,
): Boolean {
    val threshold = if (maxAvatarComplexity > 0) {
        (maxAvatarComplexity / 4).coerceAtLeast(15_000)
    } else {
        30_000
    }
    return score >= threshold
}

/**
 * Compact self Avatar Rendering Cost (ARC) summary card matching the approved Material 3 dark
 * layout: total ARC score, limit pill badge, ceiling/triangle subtitle, and horizontal ceiling
 * progress bar with overrun marker.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SelfAvatarComplexitySummaryCard(
    report: AvatarComplexityReport?,
    maxAvatarComplexity: Int,
    modifier: Modifier = Modifier,
    cardTestTag: String = "outfits_self_arc_card",
    unavailableTestTag: String = "outfits_self_arc_unavailable",
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    Surface(
        shape = look.cardShape,
        color = cs.surfaceContainer,
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.5f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag(cardTestTag),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(look.densityTokens.cardContentPadding),
            verticalArrangement = Arrangement.spacedBy(look.densityTokens.listSpacing),
        ) {
            if (report == null) {
                Text(
                    text = stringResource(R.string.outfits_arc_unavailable),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.testTag(unavailableTestTag),
                )
            } else {
                SelfAvatarComplexityMetricsContent(
                    report = report,
                    maxAvatarComplexity = maxAvatarComplexity,
                    containerSurface = cs.surfaceContainer,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SelfAvatarComplexityMetricsContent(
    report: AvatarComplexityReport,
    maxAvatarComplexity: Int,
    modifier: Modifier = Modifier,
    containerSurface: Color = MaterialTheme.colorScheme.surfaceContainer,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val hasLimit = maxAvatarComplexity > 0
    val isAboveLimit = hasLimit && report.score > maxAvatarComplexity
    val formattedScore = formatArcInteger(report.score)
    val formattedTris = formatArcInteger(report.triangleEstimate)
    val formattedLimit = if (hasLimit) formatArcInteger(maxAvatarComplexity) else null

    val badgeLabel = when {
        !hasLimit -> stringResource(R.string.outfits_arc_unlimited)
        isAboveLimit -> stringResource(R.string.outfits_arc_above_limit, formattedLimit!!)
        else -> stringResource(R.string.outfits_arc_within_limit, formattedLimit!!)
    }
    val complexityColors = resolveAvatarComplexityColors(
        colorScheme = cs,
        isAboveLimit = isAboveLimit,
        containerSurface = containerSurface,
    )

    val subtitle = when {
        !hasLimit -> stringResource(R.string.outfits_arc_tris_only, formattedTris)

        isAboveLimit -> stringResource(
            R.string.outfits_arc_over_ceiling_tris,
            formatArcInteger(report.score - maxAvatarComplexity),
            formattedTris,
        )

        else -> stringResource(
            R.string.outfits_arc_ceiling_tris,
            formattedLimit!!,
            formattedTris,
        )
    }

    val density = look.densityTokens
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(density.listSpacing),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            verticalArrangement = Arrangement.spacedBy(density.rowVerticalPadding),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.outfits_arc_score, formattedScore),
                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                fontWeight = FontWeight.Bold,
                color = cs.onSurface,
            )
            Surface(
                shape = look.badgeShape,
                color = complexityColors.badgeContainerColor,
                border = BorderStroke(1.dp, complexityColors.badgeBorderColor),
            ) {
                Text(
                    text = badgeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = complexityColors.badgeTextColor,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
                )
            }
        }

        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
            color = cs.onSurfaceVariant,
        )

        if (hasLimit) {
            val scaleMax = if (isAboveLimit) {
                (report.score * 1.14f).coerceAtLeast(maxAvatarComplexity * 1.15f)
            } else {
                maxAvatarComplexity.toFloat()
            }
            val fillFraction = (report.score / scaleMax).coerceIn(0f, 1f)
            val ceilingFraction = if (isAboveLimit) {
                (maxAvatarComplexity / scaleMax).coerceIn(0.05f, 0.95f)
            } else {
                null
            }

            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(8.dp)
                    .clip(look.badgeShape)
                    .background(cs.surfaceContainerHighest),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(fillFraction)
                        .fillMaxHeight()
                        .clip(look.badgeShape)
                        .background(complexityColors.badgeAccent),
                )
                if (ceilingFraction != null) {
                    Box(
                        modifier = Modifier
                            .offset(x = maxWidth * ceilingFraction)
                            .width(2.dp)
                            .fillMaxHeight()
                            .background(complexityColors.ceilingMarkerColor),
                    )
                }
            }
        }
    }
}
