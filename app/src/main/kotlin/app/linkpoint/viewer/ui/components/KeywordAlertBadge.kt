package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.ResolvedKeywordAlertStyle

/**
 * Non-color visual indicator rendered alongside matched chat messages so keyword alerts
 * remain perceivable without relying on hue alone (WCAG 2.2 SC 1.4.1).
 */
@Composable
fun KeywordAlertBadge(
    style: ResolvedKeywordAlertStyle,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = style.badgeContainer,
        border = BorderStroke(1.dp, style.badgeBorder),
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.NotificationsActive,
                contentDescription = null,
                tint = style.badgeContent,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = stringResource(R.string.chat_keyword_alert_badge),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = style.badgeContent,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
