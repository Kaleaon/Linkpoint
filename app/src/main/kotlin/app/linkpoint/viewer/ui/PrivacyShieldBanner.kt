package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.PrivacyShieldState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus

/**
 * Compact top-bar indicator and one-tap exit pill surfaced across all navigation tabs and
 * `NavChrome` layouts whenever [PrivacyShieldState.isActive] is `true`.
 */
@Composable
internal fun PrivacyShieldHeaderPill(
    privacyShield: PrivacyShieldState,
    compact: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!privacyShield.isActive) return
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val pillShape = look.badgeShape
    val pillContentDescription = stringResource(R.string.privacy_shield_topbar_pill_cd)
    val pillStateDescription = if (privacyShield.screenRecordingActive) {
        stringResource(R.string.privacy_shield_topbar_state_recording)
    } else {
        stringResource(R.string.privacy_shield_topbar_state_active)
    }
    val clickActionLabel = if (privacyShield.screenRecordingActive) {
        stringResource(R.string.privacy_shield_topbar_recording_action)
    } else {
        stringResource(R.string.privacy_shield_topbar_turn_off_action)
    }

    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .minimumInteractiveComponentSize()
            .clip(pillShape)
            .audioClickable(
                role = Role.Button,
                onClickLabel = clickActionLabel,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) {
                contentDescription = pillContentDescription
                stateDescription = pillStateDescription
            }
            .testTag("topbar_privacy_shield_pill"),
        contentAlignment = Alignment.Center,
    ) {
        ThemedSurface(
            role = ThemedSurfaceRole.BADGE,
            shape = pillShape,
            containerColor = cs.tertiaryContainer,
            contentColor = cs.onTertiaryContainer,
            border = BorderStroke(look.controlBorderWidth, cs.tertiary),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = if (compact) 8.dp else 10.dp, vertical = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Shield,
                    contentDescription = null,
                    tint = cs.onTertiaryContainer,
                    modifier = Modifier.size(16.dp),
                )
                if (!compact) {
                    Text(
                        text = stringResource(R.string.privacy_shield_topbar_pill_label),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onTertiaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * Non-blocking privacy notice banner surfaced on Android 14+ when a screenshot is detected while
 * Privacy Shield is inactive.
 */
@Composable
internal fun PrivacyShieldScreenshotBanner(
    onEnablePrivacyShield: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    applyTopInsetPadding: Boolean = true,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val title = stringResource(R.string.privacy_shield_screenshot_banner_title)
    val body = stringResource(R.string.privacy_shield_screenshot_banner_body)

    ThemedSurface(
        role = ThemedSurfaceRole.PANEL,
        border = BorderStroke(look.controlBorderWidth, cs.primary.copy(alpha = 0.65f)),
        modifier = modifier
            .then(
                if (applyTopInsetPadding) {
                    Modifier
                        .safeTopBarPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp)
                } else {
                    Modifier
                },
            )
            .widthIn(max = 460.dp)
            .fillMaxWidth()
            .linkpointPoliteStatus("$title. $body")
            .testTag("privacy_shield_screenshot_banner"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, top = 10.dp, end = 6.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Shield,
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(20.dp),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            ThemedButton(
                onClick = onEnablePrivacyShield,
                variant = ThemedButtonVariant.TONAL,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("privacy_shield_screenshot_banner_enable"),
            ) {
                Text(
                    text = stringResource(R.string.privacy_shield_screenshot_banner_enable),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            ThemedIconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("privacy_shield_screenshot_banner_dismiss"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.login_disconnect_dismiss_cd),
                    tint = cs.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
