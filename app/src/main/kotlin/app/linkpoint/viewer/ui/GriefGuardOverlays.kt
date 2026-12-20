package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.scene.GriefGuardAnomalyKind
import app.linkpoint.core.scene.GriefGuardIncident
import app.linkpoint.core.scene.GriefGuardState
import app.linkpoint.viewer.GriefPanicShieldState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedSwitchRow
import java.util.UUID

@Composable
internal fun griefGuardReasonLabel(reason: GriefGuardAnomalyKind): String = when (reason) {
    GriefGuardAnomalyKind.PARTICLE_FLOOD -> stringResource(R.string.world_grief_guard_reason_particle_flood)
    GriefGuardAnomalyKind.SOUND_SPAM -> stringResource(R.string.world_grief_guard_reason_sound_spam)
    GriefGuardAnomalyKind.AVATAR_CRASHER_ARC -> stringResource(R.string.world_grief_guard_reason_crasher_arc)
    GriefGuardAnomalyKind.AVATAR_ATTACHMENT_BURST -> stringResource(R.string.world_grief_guard_reason_attachment_burst)
}

/**
 * Non-blocking HUD banner rendered in [WorldScreen]'s Top-Center banner slot when either
 * Grief Panic Shield is active or [app.linkpoint.core.scene.GriefGuardCoordinator] has
 * auto-quarantined a griefing source.
 */
@Composable
internal fun GriefGuardHudBanner(
    panicShield: GriefPanicShieldState,
    griefGuardState: GriefGuardState,
    onOpenQuarantineTray: () -> Unit,
    onTurnOffPanicShield: () -> Unit,
    onUndoIncident: (UUID) -> Unit,
    onDismissBanner: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    val latestIncident = griefGuardState.latestBannerIncident
    val showPanicMode = panicShield.active

    ThemedCard(
        containerColor = if (showPanicMode) cs.errorContainer else cs.secondaryContainer,
        contentColor = if (showPanicMode) cs.onErrorContainer else cs.onSecondaryContainer,
        accentBarColor = if (showPanicMode) cs.error else cs.secondary,
        modifier = modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite }
            .testTag("world_grief_guard_banner"),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = density.cardPadding, vertical = density.listSpacing),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                Icon(
                    imageVector = if (showPanicMode) Icons.Filled.Security else Icons.Filled.Shield,
                    contentDescription = null,
                    tint = if (showPanicMode) cs.onErrorContainer else cs.onSecondaryContainer,
                    modifier = Modifier.size(18.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
                ) {
                    if (showPanicMode) {
                        Text(
                            text = stringResource(R.string.world_grief_guard_panic_banner_title),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onErrorContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(R.string.world_grief_guard_panic_banner_body),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onErrorContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else if (latestIncident != null) {
                        val targetLabel = latestIncident.objectName
                            ?: latestIncident.offenderName
                            ?: latestIncident.targetId.toString().take(8)
                        Text(
                            text = stringResource(R.string.world_grief_guard_quarantine_banner_title, targetLabel),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                            color = cs.onSecondaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = "${griefGuardReasonLabel(latestIncident.reason)} • ${latestIncident.detail}",
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSecondaryContainer,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            ThemedFlowActionRow(
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing, Alignment.End),
            ) {
                if (!showPanicMode && latestIncident != null) {
                    ThemedButton(
                        onClick = { onUndoIncident(latestIncident.targetId) },
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("world_grief_guard_undo_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.world_grief_guard_action_undo),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }
                ThemedButton(
                    onClick = onOpenQuarantineTray,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("world_grief_guard_open_tray_button"),
                ) {
                    Text(
                        text = if (griefGuardState.activeIncidentCount > 0) {
                            stringResource(
                                R.string.world_tools_grief_quarantine_tray_count,
                                griefGuardState.activeIncidentCount,
                            )
                        } else {
                            stringResource(R.string.world_grief_guard_action_quarantine)
                        },
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                if (showPanicMode) {
                    ThemedButton(
                        onClick = onTurnOffPanicShield,
                        variant = ThemedButtonVariant.TONAL,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("world_grief_guard_disable_shield_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.world_grief_guard_action_turn_off),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                } else {
                    ThemedIconButton(
                        onClick = onDismissBanner,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("world_grief_guard_dismiss_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.world_grief_guard_action_dismiss),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Quarantine & Incident Tray sheet providing one-tap Grief Panic Shield control plus per-incident
 * Restore (session-exempt), Blacklist Permanently, and Report Abuse (pre-filled dialog) actions.
 */
@Composable
internal fun GriefGuardQuarantineTraySheet(
    panicShield: GriefPanicShieldState,
    griefGuardState: GriefGuardState,
    onSetPanicShieldActive: (Boolean) -> Unit,
    onRestoreIncident: (UUID) -> Unit,
    onPromotePermanent: (GriefGuardIncident) -> Unit,
    onReportAbuse: (GriefGuardIncident) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = density.sectionSpacing)
            .testTag("grief_guard_quarantine_tray"),
        verticalArrangement = Arrangement.spacedBy(density.sectionSpacing),
    ) {
        ThemedCard(
            containerColor = if (panicShield.active) cs.errorContainer else cs.surfaceContainerHigh,
            contentColor = if (panicShield.active) cs.onErrorContainer else cs.onSurface,
            accentBarColor = if (panicShield.active) cs.error else cs.primary,
            modifier = Modifier.fillMaxWidth(),
        ) {
            ThemedSwitchRow(
                title = stringResource(R.string.world_grief_guard_panic_toggle_title),
                summary = stringResource(R.string.world_grief_guard_panic_toggle_subtitle),
                checked = panicShield.active,
                onCheckedChange = onSetPanicShieldActive,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp)
                    .testTag("grief_guard_tray_panic_switch"),
            )
        }

        ThemedSectionTitle(
            title = stringResource(
                R.string.world_grief_guard_incidents_header,
                griefGuardState.incidents.size,
            ),
        )

        if (griefGuardState.incidents.isEmpty()) {
            ThemedCard(
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.world_grief_guard_incidents_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp),
                )
            }
        } else {
            for (incident in griefGuardState.incidents) {
                GriefGuardIncidentCard(
                    incident = incident,
                    onRestore = { onRestoreIncident(incident.targetId) },
                    onPromotePermanent = { onPromotePermanent(incident) },
                    onReportAbuse = { onReportAbuse(incident) },
                )
            }
        }
    }
}

@Composable
private fun GriefGuardIncidentCard(
    incident: GriefGuardIncident,
    onRestore: () -> Unit,
    onPromotePermanent: () -> Unit,
    onReportAbuse: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    val displayTitle = incident.objectName
        ?: incident.offenderName
        ?: incident.targetId.toString().take(8)
    val offenderText = incident.offenderName ?: incident.offenderId?.toString()?.take(8) ?: "—"
    val locationText = ReportAbuseValidation.formatLocation(incident.regionName, incident.position)
    val statusText = when {
        incident.restored -> stringResource(R.string.world_grief_guard_status_restored)
        incident.promotedPermanent -> stringResource(R.string.world_grief_guard_status_permanent)
        else -> stringResource(R.string.world_grief_guard_status_temporary)
    }

    ThemedCard(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("grief_guard_incident_card_${incident.id}"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(density.cardPadding),
            verticalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            Text(
                text = displayTitle,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${griefGuardReasonLabel(incident.reason)} • ${incident.detail}",
                style = MaterialTheme.typography.bodySmall,
                color = cs.error,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "$offenderText • $locationText",
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
            ThemedFlowActionRow(
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
            ) {
                ThemedButton(
                    onClick = onRestore,
                    enabled = !incident.restored,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grief_guard_restore_${incident.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Restore,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.world_grief_guard_action_restore),
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                ThemedButton(
                    onClick = onPromotePermanent,
                    enabled = !incident.promotedPermanent,
                    variant = ThemedButtonVariant.TONAL,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grief_guard_blacklist_${incident.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Block,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.world_grief_guard_action_blacklist),
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
                ThemedButton(
                    onClick = onReportAbuse,
                    variant = ThemedButtonVariant.PRIMARY,
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("grief_guard_report_${incident.id}"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Flag,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.world_grief_guard_action_report_abuse),
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        }
    }
}
