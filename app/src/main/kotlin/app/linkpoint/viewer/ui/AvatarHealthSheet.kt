package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material.icons.filled.Animation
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.linkpoint.core.AvatarHealthSnapshot
import app.linkpoint.core.model.AttachmentPoints
import app.linkpoint.core.model.AttachmentResourcesReport
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.scene.AttachmentComplexity
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.audioClickable
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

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
    onOpenAnimationExplorer: () -> Unit = {},
) {
    val context = LocalContext.current
    val cs = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val connState by host.session.state.collectAsState()
    val isConnected = connState == ConnectionState.CONNECTED
    val isSessionOutfitMutationBusy by host.session.isOutfitMutationBusy.collectAsState()
    val activeOutfitOperationFolderId by host.session.activeOutfitOperationFolderId.collectAsState()
    val isOutfitMutationBusy = InventoryActionLogic.isOutfitMutationBusy(isSessionOutfitMutationBusy, activeOutfitOperationFolderId)
    val canMutateOutfit = InventoryActionLogic.canMutateOutfit(isConnected, isOutfitMutationBusy)
    val capabilities by host.session.capabilities.collectAsState()
    val hasAttachmentResourcesCap = !capabilities["AttachmentResources"].isNullOrBlank()
    val appearanceRevision by host.session.scene.appearanceRevision.collectAsState()
    val structuralRevision by host.session.scene.structuralRevision.collectAsState()
    val objectProps by host.session.objectProperties.collectAsState()
    val inv by host.session.inventory.collectAsState()
    val scriptControls by host.session.scriptControls.collectAsState()
    val rendererSelfComplexity by host.selfAvatarComplexity.collectAsState()
    val maxAvatarComplexity by host.maxAvatarComplexity.collectAsState()
    val selfId = host.session.selfId
    val selfComplexity = remember(
        rendererSelfComplexity,
        structuralRevision,
        maxAvatarComplexity,
        objectProps,
        selfId,
    ) {
        host.resolveSelfAvatarComplexity(rendererSelfComplexity)
    }
    var showAllComplexityAttachments by remember { mutableStateOf(false) }
    val snapshot = remember(appearanceRevision, scriptControls, connState) {
        if (isConnected) {
            runCatching { host.session.avatarHealthSnapshot() }.getOrElse { AvatarHealthSnapshot() }
        } else {
            AvatarHealthSnapshot()
        }
    }
    val skeletonResetStatus = stringResource(R.string.world_avatar_health_skeleton_reset_status)
    val offlineHint = stringResource(R.string.world_avatar_health_offline_hint)
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var statusIsError by remember { mutableStateOf(false) }
    fun setRecoveryStatus(message: String) {
        statusMessage = message
        statusIsError = false
    }
    var scriptsState by remember {
        mutableStateOf<ResourceLoadState<AttachmentResourcesReport>>(
            if (!isConnected || !hasAttachmentResourcesCap) {
                ResourceLoadState.Unavailable
            } else {
                ResourceLoadState.Idle
            },
        )
    }

    fun refreshAttachmentScripts() {
        if (!isConnected || !hasAttachmentResourcesCap) {
            scriptsState = ResourceLoadState.Unavailable
            return
        }
        scriptsState = ResourceLoadState.Loading
        scope.launch {
            scriptsState = try {
                host.session.requestAttachmentResources().toResourceLoadState(context)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ResourceLoadState.Error(e.toUserFacingError(context))
            }
        }
    }

    LaunchedEffect(isConnected, hasAttachmentResourcesCap) {
        refreshAttachmentScripts()
    }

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

        // Recovery action rows
        Column(modifier = Modifier.fillMaxWidth()) {
            AvatarHealthActionRow(
                icon = Icons.Filled.Animation,
                title = stringResource(R.string.world_avatar_health_animation_explorer_title),
                subtitle = stringResource(R.string.world_avatar_health_animation_explorer_subtitle),
                onClick = onOpenAnimationExplorer,
                modifier = Modifier.testTag("avatar_health_open_animation_explorer"),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
            AvatarHealthActionRow(
                icon = Icons.Filled.PauseCircle,
                title = stringResource(R.string.world_avatar_health_stop_anims_title),
                subtitle = stringResource(R.string.world_avatar_health_stop_anims_subtitle),
                onClick = { setRecoveryStatus(host.stopAvatarAnimationsForRecovery().formatLocalized(context)) },
                modifier = Modifier.testTag("avatar_health_stop_anims"),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
            AvatarHealthActionRow(
                icon = Icons.Filled.LockReset,
                title = stringResource(R.string.world_avatar_health_stop_revoke_title),
                subtitle = stringResource(R.string.world_avatar_health_stop_revoke_subtitle),
                onClick = { setRecoveryStatus(host.stopAnimationsAndRevokeForRecovery().formatLocalized(context)) },
                modifier = Modifier.testTag("avatar_health_stop_and_revoke"),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
            AvatarHealthActionRow(
                icon = Icons.Filled.AccessibilityNew,
                title = stringResource(R.string.world_avatar_health_reset_skeleton_title),
                subtitle = stringResource(R.string.world_avatar_health_reset_skeleton_subtitle),
                onClick = {
                    onResetSkeleton()
                    setRecoveryStatus(skeletonResetStatus)
                },
                modifier = Modifier.testTag("avatar_health_reset_skeleton"),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
            AvatarHealthActionRow(
                icon = Icons.Filled.Sync,
                title = stringResource(R.string.world_avatar_health_refresh_attachments_title),
                subtitle = stringResource(R.string.world_avatar_health_refresh_attachments_subtitle),
                onClick = { setRecoveryStatus(host.refreshAttachmentsForRecovery().formatLocalized(context)) },
                modifier = Modifier.testTag("avatar_health_refresh_attachments"),
            )
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
            AvatarHealthActionRow(
                icon = Icons.Filled.AutoFixHigh,
                title = stringResource(R.string.world_avatar_health_force_appearance_title),
                subtitle = stringResource(R.string.world_avatar_health_force_appearance_subtitle),
                onClick = { setRecoveryStatus(host.forceAppearanceUpdateForRecovery().formatLocalized(context)) },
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
        val displayStatusIsError = if (statusMessage != null) statusIsError else !isConnected
        if (displayStatus != null) {
            Text(
                text = displayStatus,
                style = MaterialTheme.typography.labelMedium,
                color = if (displayStatusIsError) cs.error else cs.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp)
                    .linkpointPoliteStatus()
                    .testTag("avatar_health_status"),
            )
        }

        // Self Avatar Complexity (ARC) breakdown & one-tap detach
        Surface(
            shape = LocalLinkpointLook.current.cardShape,
            color = cs.surfaceContainerLow,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("avatar_health_complexity_section"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.world_avatar_health_complexity_title),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = cs.onSurface,
                )
                val complexityReport = selfComplexity
                if (complexityReport == null) {
                    Text(
                        text = stringResource(R.string.world_avatar_health_complexity_unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier
                            .linkpointPoliteStatus()
                            .testTag("avatar_health_complexity_status"),
                    )
                } else {
                    SelfAvatarComplexityMetricsContent(
                        report = complexityReport,
                        maxAvatarComplexity = maxAvatarComplexity,
                        modifier = Modifier.testTag("avatar_health_complexity_summary"),
                        containerSurface = cs.surfaceContainerLow,
                    )
                    val entries = complexityReport.attachments
                    if (entries.isEmpty()) {
                        Text(
                            text = stringResource(R.string.world_avatar_health_complexity_empty),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier
                                .linkpointPoliteStatus()
                                .testTag("avatar_health_complexity_status"),
                        )
                    } else {
                        val visibleEntries = if (showAllComplexityAttachments || entries.size <= 5) {
                            entries
                        } else {
                            entries.take(5)
                        }
                        val detachLabel = stringResource(R.string.world_avatar_health_complexity_detach)
                        for ((idx, entry) in visibleEntries.withIndex()) {
                            if (idx > 0) {
                                HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
                            }
                            val resolvedName = resolveComplexityAttachmentName(
                                entry = entry,
                                host = host,
                                inv = inv,
                            )
                            val pointLabel = if (entry.attachmentPoint > 0) {
                                AttachmentPoints.nameOf(entry.attachmentPoint)
                            } else {
                                ""
                            }
                            val metricsLine = if (pointLabel.isNotBlank()) {
                                stringResource(
                                    R.string.world_avatar_health_complexity_entry_point_metrics,
                                    pointLabel,
                                    formatArcInteger(entry.score),
                                    formatArcInteger(entry.triangleEstimate),
                                )
                            } else {
                                stringResource(
                                    R.string.world_avatar_health_complexity_entry_metrics,
                                    formatArcInteger(entry.score),
                                    formatArcInteger(entry.triangleEstimate),
                                )
                            }
                            val isHeavy = isHeavyAttachmentComplexity(entry.score, maxAvatarComplexity)
                            val detachCd = AccessibleControlsDefaults.formatEntityActionLabel(detachLabel, resolvedName)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp)
                                    .testTag("avatar_health_complexity_row_${entry.localId}"),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = resolvedName,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = metricsLine,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        color = if (isHeavy) cs.secondary else cs.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                ThemedButton(
                                    onClick = {
                                        if (!canMutateOutfit) return@ThemedButton
                                        val pointNameLower = pointLabel.lowercase()
                                        val attachId = entry.attachItemId
                                        val res = if (attachId != null) {
                                            host.session.detachInventoryItemResult(
                                                attachId,
                                                pointNameLower.ifEmpty {
                                                    host.session.resolveAttachmentPointName(attachId).orEmpty()
                                                },
                                            )
                                        } else {
                                            host.session.detachWornObjectResult(entry.localId, pointNameLower)
                                        }
                                        val outcome = InventoryActionLogic.formatOutfitActionOutcome(ctx, res) {
                                            ctx.getString(R.string.outfits_item_detached, resolvedName)
                                        }
                                        statusMessage = outcome.message
                                        statusIsError = outcome.isError
                                    },
                                    enabled = canMutateOutfit,
                                    variant = ThemedButtonVariant.OUTLINED,
                                    modifier = Modifier
                                        .defaultMinSize(minHeight = 48.dp)
                                        .semantics { contentDescription = detachCd }
                                        .testTag("avatar_health_complexity_detach_${entry.localId}"),
                                ) {
                                    Text(detachLabel)
                                }
                            }
                        }
                        if (entries.size > 5) {
                            ThemedButton(
                                onClick = { showAllComplexityAttachments = !showAllComplexityAttachments },
                                variant = ThemedButtonVariant.OUTLINED,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .defaultMinSize(minHeight = 48.dp)
                                    .testTag("avatar_health_complexity_toggle_all"),
                            ) {
                                Text(
                                    text = if (showAllComplexityAttachments) {
                                        stringResource(R.string.world_avatar_health_complexity_show_less)
                                    } else {
                                        stringResource(R.string.world_avatar_health_complexity_show_all, entries.size)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }

        // Worn attachment script memory (AttachmentResources capability)
        Surface(
            shape = MaterialTheme.shapes.medium,
            color = cs.surfaceContainerLow,
            border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("avatar_health_scripts_section"),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.world_avatar_health_scripts_title),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                        modifier = Modifier.weight(1f),
                    )
                    ThemedButton(
                        onClick = ::refreshAttachmentScripts,
                        enabled = scriptsState !is ResourceLoadState.Loading,
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("avatar_health_scripts_refresh"),
                    ) {
                        Text(stringResource(R.string.world_avatar_health_scripts_refresh))
                    }
                }

                when (val currentScripts = scriptsState) {
                    ResourceLoadState.Idle,
                    ResourceLoadState.Loading,
                    -> {
                        Text(
                            text = stringResource(R.string.world_avatar_health_scripts_loading),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier
                                .linkpointPoliteStatus()
                                .testTag("avatar_health_scripts_status"),
                        )
                    }

                    ResourceLoadState.Unavailable -> {
                        Text(
                            text = stringResource(R.string.world_avatar_health_scripts_unavailable),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.onSurfaceVariant,
                            modifier = Modifier
                                .linkpointPoliteStatus()
                                .testTag("avatar_health_scripts_status"),
                        )
                    }

                    is ResourceLoadState.Error -> {
                        Text(
                            text = stringResource(R.string.world_avatar_health_scripts_error, currentScripts.message),
                            style = MaterialTheme.typography.bodySmall,
                            color = cs.error,
                            modifier = Modifier
                                .linkpointPoliteStatus()
                                .testTag("avatar_health_scripts_status"),
                        )
                    }

                    is ResourceLoadState.Loaded -> {
                        val report = currentScripts.data
                        val summaryLine =
                            if (report.summary.availableMemoryKb != null) {
                                stringResource(
                                    R.string.world_avatar_health_scripts_summary_with_limit,
                                    report.summary.usedMemoryKb.toString(),
                                    report.summary.availableMemoryKb.toString(),
                                    report.summary.usedUrls.toString(),
                                )
                            } else {
                                stringResource(
                                    R.string.world_avatar_health_scripts_summary,
                                    report.summary.usedMemoryKb.toString(),
                                    report.summary.usedUrls.toString(),
                                )
                            }
                        Text(
                            text = summaryLine,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = cs.primary,
                            modifier = Modifier.testTag("avatar_health_scripts_summary"),
                        )
                        if (report.attachments.isEmpty()) {
                            Text(
                                text = stringResource(R.string.world_avatar_health_scripts_empty),
                                style = MaterialTheme.typography.bodySmall,
                                color = cs.onSurfaceVariant,
                                modifier = Modifier
                                    .linkpointPoliteStatus()
                                    .testTag("avatar_health_scripts_status"),
                            )
                        } else {
                            for ((idx, entry) in report.attachments.withIndex()) {
                                if (idx > 0) {
                                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.25f))
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(end = 8.dp),
                                    ) {
                                        Text(
                                            text = entry.name,
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.Medium,
                                            color = cs.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (entry.attachmentPoint.isNotBlank()) {
                                            Text(
                                                text = entry.attachmentPoint,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = cs.onSurfaceVariant,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                        }
                                    }
                                    Text(
                                        text = stringResource(
                                            R.string.world_avatar_health_scripts_entry_metrics,
                                            entry.memoryKb.toString(),
                                            entry.urls.toString(),
                                        ),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = cs.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Primary Full Avatar Reset CTA
        ThemedButton(
            onClick = { setRecoveryStatus(host.fullAvatarResetForRecovery(onResetSkeleton = onResetSkeleton).formatLocalized(context)) },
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
            .audioClickable(role = Role.Button, onClick = onClick)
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

internal fun resolveComplexityAttachmentName(
    entry: AttachmentComplexity,
    host: ViewerHost,
    inv: InventoryState,
): String {
    entry.displayName?.takeIf { it.isNotBlank() }?.let { return it }
    host.session.objectPropertiesFor(entry.localId, entry.fullId)?.name?.takeIf { it.isNotBlank() }?.let { return it }
    entry.attachItemId?.let { itemId ->
        inv.findItem(itemId)?.let { item ->
            inv.resolveItem(item).name.ifBlank { item.name }.takeIf { it.isNotBlank() }?.let { return it }
        }
    }
    return if (entry.attachmentPoint > 0) {
        AttachmentPoints.nameOf(entry.attachmentPoint)
    } else {
        "Attachment"
    }
}
