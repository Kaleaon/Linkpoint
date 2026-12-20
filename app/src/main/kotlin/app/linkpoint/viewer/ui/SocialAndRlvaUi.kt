package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.Vibration
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert

/**
 * Audit panel showing active Firestorm-compatible RLVa restrictions grouped by issuing object,
 * with a one-tap emergency clear button. RLVa is strictly OFF by default in Settings.
 */
@Composable
fun RlvaAuditSheet(
    host: ViewerHost,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInSheet: Boolean = false,
) {
    val enabled by host.rlvaEnabled.collectAsState()
    val restrictions by host.session.rlvaRestrictions.collectAsState()
    val cs = MaterialTheme.colorScheme

    ThemedToolPanel(
        title = stringResource(R.string.social_rlva_audit_panel_title),
        subtitle = if (!enabled) {
            stringResource(R.string.social_rlva_audit_panel_subtitle_off)
        } else {
            pluralStringResource(R.plurals.social_rlva_audit_panel_subtitle_active, restrictions.size, restrictions.size)
        },
        accentColor = if (restrictions.isNotEmpty()) cs.tertiary else cs.primary,
        onClose = onClose,
        embeddedInSheet = embeddedInSheet,
        modifier = modifier.testTag("rlva_audit_sheet"),
    ) {
        if (!enabled) {
            Text(
                text = stringResource(R.string.social_social_and_rlva_restrainedlove_api_rlva_is_disabled),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
            return@ThemedToolPanel
        }

        if (restrictions.isEmpty()) {
            Text(
                text = stringResource(R.string.social_social_and_rlva_rlva_is_active_no_objects),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
        } else {
            val rlva = host.session.rlva
            val activeFlags = buildList {
                if (!rlva.canFly()) add(stringResource(R.string.social_rlva_flag_fly_locked))
                if (!rlva.canAlwaysRun()) add(stringResource(R.string.social_rlva_flag_always_run_locked))
                if (!rlva.canTempRun()) add(stringResource(R.string.social_rlva_flag_sprint_locked))
                if (!rlva.canSit()) add(stringResource(R.string.social_rlva_flag_sit_locked))
                if (!rlva.canSitGround()) add(stringResource(R.string.social_rlva_flag_ground_sit_locked))
                rlva.maxSitDistanceMeters()?.let { dist ->
                    add(stringResource(R.string.social_rlva_guard_sit_max, LocaleFormatters.formatMeters(dist)))
                }
                if (!rlva.canOpenInventory()) add(stringResource(R.string.social_rlva_flag_inventory_locked))
                if (!rlva.canOpenWorldMap()) add(stringResource(R.string.social_rlva_flag_world_map_locked))
                if (!rlva.canShowMinimap()) add(stringResource(R.string.social_rlva_flag_minimap_hidden))
                if (!rlva.canShowNames()) add(stringResource(R.string.social_rlva_flag_names_hidden))
                if (!rlva.canShowLocation()) add(stringResource(R.string.social_rlva_flag_location_hidden))
                if (!rlva.canShowHud()) add(stringResource(R.string.social_rlva_flag_huds_hidden))
                if (!rlva.canTouchHud()) add(stringResource(R.string.social_rlva_flag_hud_touch_locked))
                if (!rlva.canAcceptTeleportLure()) add(stringResource(R.string.social_rlva_flag_tp_lures_blocked))
                if (!rlva.canSetEnvironment()) add(stringResource(R.string.social_rlva_flag_env_locked))
                rlva.maxTouchDistanceMeters()?.let { dist ->
                    add(stringResource(R.string.social_rlva_guard_touch_max, LocaleFormatters.formatMeters(dist)))
                }
                rlva.minCameraDistanceMeters()?.let { floor ->
                    add(stringResource(R.string.social_rlva_guard_cam_min, LocaleFormatters.formatMeters(floor)))
                }
                rlva.maxCameraDistanceMeters()?.let { cap ->
                    add(stringResource(R.string.social_rlva_guard_cam_max, LocaleFormatters.formatMeters(cap)))
                }
                if (!rlva.canUnlockCamera()) add(stringResource(R.string.social_rlva_flag_camera_locked))
                if (rlva.visionSphereState().active) add(stringResource(R.string.social_rlva_flag_vision_sphere))
            }
            if (activeFlags.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.social_social_and_rlva_active_rlva_3_4_guards, activeFlags.joinToString(" · ")),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.tertiary,
                    modifier = Modifier.testTag("rlva_active_guards_summary"),
                )
            }
            val objectFallback = stringResource(R.string.social_rlva_object_fallback)
            val grouped = restrictions.groupBy { it.objectId }
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 260.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(grouped.entries.toList(), key = { it.key }) { (_, list) ->
                    val objName = list.firstOrNull()?.objectName?.ifBlank { objectFallback } ?: objectFallback
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        ThemedSectionTitle(objName)
                        for (r in list) {
                            val label = if (r.option.isBlank()) "@${r.behaviour}=n" else "@${r.behaviour}:${r.option}=n"
                            Text(
                                text = "  $label",
                                style = MaterialTheme.typography.labelMedium,
                                color = cs.onSurface,
                            )
                        }
                    }
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
                }
            }

            ThemedHudChip(
                label = stringResource(R.string.social_rlva_emergency_clear_all),
                icon = Icons.Filled.LockOpen,
                active = true,
                accent = cs.error,
                onClick = {
                    host.session.rlva.clearAll()
                    host.session.setRlvaEnabled(enabled)
                },
                modifier = Modifier.fillMaxWidth().testTag("rlva_emergency_clear"),
            )
        }

        ThemedHudChip(
            label = stringResource(R.string.social_rlva_disable),
            icon = Icons.Filled.Shield,
            onClick = {
                host.setRlvaEnabled(false)
                onClose()
            },
            modifier = Modifier.fillMaxWidth().testTag("rlva_disable_button"),
        )
    }
}

/**
 * Full-screen locked state shown when an active RLVa restriction (such as `@showinv=n` or
 * `@showworldmap=n`) blocks a viewer screen, always keeping emergency release actions reachable.
 */
@Composable
fun RlvaLockedScreenPlaceholder(
    title: String,
    message: String,
    onEmergencyClear: () -> Unit,
    onDisableRlva: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        ThemedToolPanel(
            title = title,
            subtitle = stringResource(R.string.social_rlva_restriction_active_subtitle),
            accentColor = cs.tertiary,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Lock,
                    contentDescription = null,
                    tint = cs.tertiary,
                    modifier = Modifier.size(24.dp),
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurface,
                )
            }
            ThemedHudChip(
                label = stringResource(R.string.social_rlva_emergency_clear_all),
                icon = Icons.Filled.LockOpen,
                active = true,
                accent = cs.error,
                onClick = onEmergencyClear,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("rlva_locked_emergency_clear"),
            )
            ThemedHudChip(
                label = stringResource(R.string.social_rlva_disable),
                icon = Icons.Filled.Shield,
                onClick = onDisableRlva,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("rlva_locked_disable"),
            )
        }
    }
}

/**
 * Non-blocking consent banner shown when an unapproved in-world scripted object sends a
 * Lovense Standard API `OwnerSay` command. Mirrors [ScriptPermissionSheetContent].
 */
@Composable
fun LovenseConsentBanner(
    host: ViewerHost,
    modifier: Modifier = Modifier,
) {
    val status by host.lovenseStatus.collectAsState()
    val doNotDisturb by host.session.doNotDisturb.collectAsState()
    if (doNotDisturb || !status.enabled || status.panicStopped) return
    val prompt = status.pendingPrompts.firstOrNull() ?: return
    val cs = MaterialTheme.colorScheme

    val scriptedObjectFallback = stringResource(R.string.social_lovense_scripted_object)
    val unknownOwnerFallback = stringResource(R.string.social_lovense_owner_unknown)
    val objectLabel = prompt.objectName.ifBlank { scriptedObjectFallback }
    val ownerLabel = prompt.ownerName.ifBlank { unknownOwnerFallback }

    ThemedToolPanel(
        title = stringResource(R.string.settings_lovense_consent_title),
        subtitle = stringResource(R.string.settings_lovense_consent_subtitle, objectLabel, ownerLabel),
        accentColor = cs.tertiary,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp)
            .testTag("lovense_consent_banner"),
    ) {
        Text(
            text = stringResource(R.string.settings_lovense_consent_requested, prompt.commandSummary, status.intensityCap),
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.linkpointAssertiveAlert(
                announcement = stringResource(R.string.social_lovense_consent_announcement, objectLabel, ownerLabel, prompt.commandSummary),
            ),
        )
        ThemedFlowActionRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            val denyLovenseCd = stringResource(R.string.social_lovense_deny_control_cd, objectLabel)
            val allowLovenseCd = stringResource(R.string.social_lovense_allow_session_cd, objectLabel)
            val trustLovenseCd = stringResource(R.string.social_lovense_trust_owner_cd, ownerLabel)
            ThemedButton(
                onClick = { host.denyLovensePrompt(prompt.objectId) },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics {
                        contentDescription = denyLovenseCd
                    }
                    .testTag("lovense_consent_deny"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Text(stringResource(R.string.settings_lovense_consent_deny))
            }
            ThemedButton(
                onClick = {
                    host.approveLovensePrompt(
                        objectId = prompt.objectId,
                        approveOwnerForSession = false,
                        trustOwnerPermanently = false,
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .semantics {
                        contentDescription = allowLovenseCd
                    }
                    .testTag("lovense_consent_allow_session"),
                variant = ThemedButtonVariant.OUTLINED,
            ) {
                Text(stringResource(R.string.settings_lovense_consent_allow_session))
            }
            if (prompt.ownerId != null) {
                ThemedButton(
                    onClick = {
                        host.approveLovensePrompt(
                            objectId = prompt.objectId,
                            approveOwnerForSession = true,
                            trustOwnerPermanently = true,
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics {
                            contentDescription = trustLovenseCd
                        }
                        .testTag("lovense_consent_trust_owner"),
                ) {
                    Text(stringResource(R.string.settings_lovense_consent_trust_owner))
                }
            }
        }
    }
}

/**
 * Floating control & 1-tap panic stop sheet for the Lovense Standard API local bridge.
 * Mirrors [RlvaAuditSheet].
 */
@Composable
fun LovenseControlSheet(
    host: ViewerHost,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
    embeddedInSheet: Boolean = false,
) {
    val config by host.lovenseConfig.collectAsState()
    val status by host.lovenseStatus.collectAsState()
    val cs = MaterialTheme.colorScheme

    val subtitleText = when {
        !config.enabled -> stringResource(R.string.settings_lovense_sheet_subtitle_off)

        status.panicStopped -> stringResource(R.string.settings_lovense_sheet_subtitle_paused)

        status.activeSessions.isNotEmpty() -> pluralStringResource(
            R.plurals.settings_lovense_sheet_subtitle_active,
            status.activeSessions.size,
            status.activeSessions.size,
            status.intensityCap,
        )

        status.toys.isNotEmpty() -> pluralStringResource(
            R.plurals.settings_lovense_sheet_subtitle_toys,
            status.toys.size,
            status.toys.size,
            status.intensityCap,
        )

        else -> stringResource(R.string.settings_lovense_sheet_subtitle_ready, status.intensityCap)
    }

    ThemedToolPanel(
        title = stringResource(R.string.settings_lovense_sheet_title),
        subtitle = subtitleText,
        accentColor = if (status.panicStopped || status.isActiveOutput) cs.error else cs.primary,
        onClose = onClose,
        embeddedInSheet = embeddedInSheet,
        modifier = modifier.testTag("lovense_control_sheet"),
    ) {
        if (!config.enabled) {
            Text(
                text = stringResource(R.string.settings_lovense_sheet_disabled_body),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
            return@ThemedToolPanel
        }

        // Primary 1-tap safety shutoff always pinned at top of sheet.
        val panicStopCd = stringResource(R.string.social_lovense_panic_stop_cd)
        ThemedHudChip(
            label = if (status.panicStopped) {
                stringResource(R.string.settings_lovense_panic_stop_engaged)
            } else {
                stringResource(R.string.settings_lovense_panic_stop_action)
            },
            icon = Icons.Filled.StopCircle,
            active = true,
            accent = cs.error,
            onClick = { host.panicStopLovense() },
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .semantics { contentDescription = panicStopCd }
                .testTag("lovense_panic_stop_button"),
        )

        if (status.panicStopped) {
            ThemedHudChip(
                label = stringResource(R.string.settings_lovense_resume_action),
                icon = Icons.Filled.PlayArrow,
                active = true,
                accent = cs.primary,
                onClick = { host.resumeLovense() },
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("lovense_resume_button"),
            )
        }

        status.lastError?.takeIf { it.isNotBlank() }?.let { err ->
            Text(
                text = stringResource(R.string.settings_lovense_last_status, err),
                style = MaterialTheme.typography.labelSmall,
                color = cs.error,
            )
        }

        if (status.toys.isNotEmpty()) {
            ThemedSectionTitle(stringResource(R.string.settings_lovense_paired_toys_header, status.toys.size))
            for (toy in status.toys) {
                val batteryText = if (toy.battery >= 0) "${toy.battery}%" else "—"
                val stateLabel = if (toy.connected) {
                    stringResource(R.string.settings_lovense_status_connected)
                } else {
                    stringResource(R.string.settings_lovense_status_offline)
                }
                Text(
                    text = stringResource(R.string.settings_lovense_paired_toy_item, toy.displayName, stateLabel, batteryText),
                    style = MaterialTheme.typography.bodySmall,
                    color = cs.onSurface,
                )
            }
        } else {
            Text(
                text = stringResource(R.string.settings_lovense_no_toys_yet),
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
            )
        }

        if (status.activeSessions.isNotEmpty()) {
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.45f))
            ThemedSectionTitle(stringResource(R.string.settings_lovense_active_objects_header, status.activeSessions.size))
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 180.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(status.activeSessions, key = { it.objectId }) { active ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = active.objectName,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = active.lastCommand,
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                        ThemedButton(
                            onClick = { host.revokeLovenseObject(active.objectId) },
                            modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Text(stringResource(R.string.settings_lovense_revoke))
                        }
                    }
                }
            }
        }

        ThemedHudChip(
            label = stringResource(R.string.settings_lovense_disable_action),
            icon = Icons.Filled.Vibration,
            onClick = {
                host.setLovenseEnabled(false)
                onClose()
            },
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("lovense_disable_button"),
        )
    }
}
