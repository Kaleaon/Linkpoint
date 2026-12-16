package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.HealthAndSafety
import androidx.compose.material.icons.filled.LockReset
import androidx.compose.material.icons.filled.PauseCircle
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.linkpoint.core.AvatarHealthSnapshot
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus

/**
 * In-world **Avatar Health** modal bottom sheet providing Firestorm / Official Second Life Viewer
 * parity for everyday avatar self-recovery without relogging:
 * - Live three-column diagnostic strip (Active animations, Animating objects, Captured controls)
 * - Five one-tap recovery rows (>= 48dp touch targets)
 * - Polite live-region status banner
 * - Full-width primary **Full Avatar Reset** action
 */
@Composable
fun AvatarHealthSheet(
    host: ViewerHost,
    onResetSkeleton: () -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInSheet: Boolean = false,
    onOpenExperiences: () -> Unit = {
        onClose()
        host.requestAppNavigation(tab = "MORE", moreScreen = "EXPERIENCES")
    },
) {
    val cs = MaterialTheme.colorScheme
    val connState by host.session.state.collectAsState()
    val isConnected = connState == ConnectionState.CONNECTED
    val appearanceRevision by host.session.scene.appearanceRevision.collectAsState()
    val scriptControls by host.session.scriptControls.collectAsState()
    val snapshot = remember(appearanceRevision, scriptControls, connState) {
        if (isConnected) host.session.avatarHealthSnapshot() else AvatarHealthSnapshot()
    }
    val skeletonResetStatus = stringResource(R.string.world_avatar_health_skeleton_reset_status)
    val offlineHint = stringResource(R.string.world_avatar_health_offline_hint)
    var statusMessage by remember { mutableStateOf<String?>(null) }

    ThemedToolPanel(
        title = stringResource(R.string.world_avatar_health_title),
        accentColor = cs.primary,
        onClose = onClose,
        closeTestTag = "avatar_health_close_button",
        closeContentDescription = stringResource(R.string.world_avatar_health_close_cd),
        scrollableBody = true,
        embeddedInSheet = embeddedInSheet,
        headerActions = {
            Icon(
                imageVector = Icons.Filled.HealthAndSafety,
                contentDescription = null,
                tint = cs.primary,
                modifier = Modifier.size(20.dp),
            )
        },
        modifier = modifier.testTag("avatar_health_sheet"),
    ) {
        // Three-column live diagnostic strip
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = cs.surfaceContainer,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("avatar_health_diagnostic_strip"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .padding(horizontal = 8.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                AvatarHealthDiagnosticCell(
                    count = snapshot.activeAnimationCount,
                    label = pluralStringResource(
                        R.plurals.world_avatar_health_active_animations,
                        snapshot.activeAnimationCount,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("avatar_health_active_anims_count"),
                )
                VerticalDivider(
                    modifier = Modifier.fillMaxHeight(),
                    color = cs.outlineVariant.copy(alpha = 0.4f),
                )
                AvatarHealthDiagnosticCell(
                    count = snapshot.animatingObjectCount,
                    label = pluralStringResource(
                        R.plurals.world_avatar_health_animating_objects,
                        snapshot.animatingObjectCount,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("avatar_health_animating_objects_count"),
                )
                VerticalDivider(
                    modifier = Modifier.fillMaxHeight(),
                    color = cs.outlineVariant.copy(alpha = 0.4f),
                )
                AvatarHealthDiagnosticCell(
                    count = snapshot.capturedControlCount,
                    label = pluralStringResource(
                        R.plurals.world_avatar_health_captured_controls,
                        snapshot.capturedControlCount,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("avatar_health_captured_controls_count"),
                )
            }
        }

        // Five full-width recovery action rows
        Column(modifier = Modifier.fillMaxWidth()) {
            AvatarHealthActionRow(
                icon = Icons.Filled.PauseCircle,
                title = stringResource(R.string.world_avatar_health_stop_anims_title),
                subtitle = stringResource(R.string.world_avatar_health_stop_anims_subtitle),
                onClick = {
                    val result = host.stopAvatarAnimationsForRecovery()
                    statusMessage = result.message
                },
                modifier = Modifier.testTag("avatar_health_stop_anims"),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
            AvatarHealthActionRow(
                icon = Icons.Filled.LockReset,
                title = stringResource(R.string.world_avatar_health_stop_revoke_title),
                subtitle = stringResource(R.string.world_avatar_health_stop_revoke_subtitle),
                onClick = {
                    val result = host.stopAnimationsAndRevokeForRecovery()
                    statusMessage = result.message
                },
                modifier = Modifier.testTag("avatar_health_stop_and_revoke"),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
            AvatarHealthActionRow(
                icon = Icons.Filled.AccessibilityNew,
                title = stringResource(R.string.world_avatar_health_reset_skeleton_title),
                subtitle = stringResource(R.string.world_avatar_health_reset_skeleton_subtitle),
                onClick = {
                    onResetSkeleton()
                    statusMessage = skeletonResetStatus
                },
                modifier = Modifier.testTag("avatar_health_reset_skeleton"),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
            AvatarHealthActionRow(
                icon = Icons.Filled.Sync,
                title = stringResource(R.string.world_avatar_health_refresh_attachments_title),
                subtitle = stringResource(R.string.world_avatar_health_refresh_attachments_subtitle),
                onClick = {
                    val result = host.refreshAttachmentsForRecovery()
                    statusMessage = result.message
                },
                modifier = Modifier.testTag("avatar_health_refresh_attachments"),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
            AvatarHealthActionRow(
                icon = Icons.Filled.AutoFixHigh,
                title = stringResource(R.string.world_avatar_health_force_appearance_title),
                subtitle = stringResource(R.string.world_avatar_health_force_appearance_subtitle),
                onClick = {
                    val result = host.forceAppearanceUpdateForRecovery()
                    statusMessage = result.message
                },
                modifier = Modifier.testTag("avatar_health_force_appearance"),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
            AvatarHealthActionRow(
                icon = Icons.Filled.Security,
                title = stringResource(R.string.world_avatar_health_experiences_title),
                subtitle = stringResource(R.string.world_avatar_health_experiences_subtitle),
                onClick = onOpenExperiences,
                modifier = Modifier.testTag("avatar_health_open_experiences"),
            )
        }

        // Live status announcement
        val displayStatus = statusMessage ?: if (!isConnected) offlineHint else null
        if (displayStatus != null) {
            Text(
                text = displayStatus,
                style = MaterialTheme.typography.labelMedium,
                color = if (!isConnected && statusMessage == null) cs.error else cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .linkpointPoliteStatus()
                    .testTag("avatar_health_status"),
            )
        }

        // Primary Full Avatar Reset CTA
        ThemedButton(
            onClick = {
                val result = host.fullAvatarResetForRecovery(onResetSkeleton = onResetSkeleton)
                statusMessage = result.message
            },
            variant = ThemedButtonVariant.PRIMARY,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("avatar_health_full_reset"),
        ) {
            Text(
                text = stringResource(R.string.world_avatar_health_full_reset_button),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
private fun AvatarHealthDiagnosticCell(
    count: Int,
    label: String,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Text(
        text = buildAnnotatedString {
            withStyle(SpanStyle(color = cs.primary, fontWeight = FontWeight.SemiBold)) {
                append(count.toString())
            }
            append(' ')
            append(label)
        },
        style = MaterialTheme.typography.labelSmall,
        color = cs.onSurface,
        textAlign = TextAlign.Center,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(horizontal = 4.dp),
    )
}

@Composable
private fun AvatarHealthActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = cs.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
