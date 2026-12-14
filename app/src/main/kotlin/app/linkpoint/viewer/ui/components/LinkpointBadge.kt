package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.ui.SettingsThemeStyle

/** Pure formatting helper for unread badge counters (`null` when `<= 0`, `"99+"` above 99). */
fun formatBadgeCount(count: Int): String? = when {
    count <= 0 -> null
    count > 99 -> "99+"
    else -> count.toString()
}

/**
 * Theme-aware, WCAG-contrast-checked unread counter badge driven solely by
 * [LocalLinkpoint.current.badge] / [LocalLinkpoint.current.onBadge] and
 * [SettingsThemeStyle.badgeShape] across all 17 `NavChrome` layout packs.
 */
@Composable
fun LinkpointBadge(
    count: Int,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    tag: String? = null,
) {
    val label = formatBadgeCount(count) ?: return
    val extra = LocalLinkpoint.current
    val layout = LocalLinkpointLayout.current
    val shape = SettingsThemeStyle.badgeShape(layout)
    val cd = contentDescription ?: "$count unread"
    val baseModifier = modifier
        .defaultMinSize(minWidth = 18.dp, minHeight = 18.dp)
        .clip(shape)
        .background(extra.badge)
        .padding(horizontal = 5.dp, vertical = 1.dp)
        .semantics(mergeDescendants = true) {
            this.contentDescription = cd
        }
    Box(
        modifier = if (tag != null) baseModifier.testTag(tag) else baseModifier,
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = extra.onBadge,
            style = MaterialTheme.typography.labelSmall.copy(
                fontSize = 10.sp,
                lineHeight = 12.sp,
                fontWeight = FontWeight.Bold,
            ),
            maxLines = 1,
        )
    }
}

/**
 * Anchors a [LinkpointBadge] to the top-end corner of a navigation tab icon across
 * docks, bottom bars, and navigation rails.
 */
@Composable
fun BadgedTabIcon(
    badgeCount: Int,
    modifier: Modifier = Modifier,
    tag: String? = null,
    content: @Composable () -> Unit,
) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        content()
        if (badgeCount > 0) {
            LinkpointBadge(
                count = badgeCount,
                tag = tag,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = 8.dp, y = (-6).dp),
            )
        }
    }
}
