package app.linkpoint.viewer.ui.crystal

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.AccountMaturityState
import app.linkpoint.core.model.MaturityRating
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.model.TeleportMessages
import app.linkpoint.core.model.TeleportPhase
import app.linkpoint.core.model.TeleportPresentationMode
import app.linkpoint.core.model.TeleportSessionState
import app.linkpoint.core.net.MapBlockInfo
import app.linkpoint.viewer.LocalizedContextProvider
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpointMotion
import app.linkpoint.viewer.theme.MotionProfile
import app.linkpoint.viewer.theme.MotionResolver
import app.linkpoint.viewer.theme.ResolvedMotionTokens
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.SearchableTeleportHistoryDropdown
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedLinearTrack
import app.linkpoint.viewer.ui.components.TransitionPoliteAnnouncer
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.rememberReducedMotionEnabled
import app.linkpoint.viewer.ui.safeTopBarPadding

data class TeleportMilestone(
    val key: String,
    @StringRes val labelRes: Int,
    val minPercent: Int,
    val icon: ImageVector,
)

val TELEPORT_MILESTONES = listOf(
    TeleportMilestone("initiating", R.string.teleport_milestone_resolve, 15, Icons.Filled.Place),
    TeleportMilestone("contacting", R.string.teleport_milestone_contact, 40, Icons.Filled.Radio),
    TeleportMilestone("preparing", R.string.teleport_milestone_prepare, 65, Icons.Filled.Description),
    TeleportMilestone("arriving", R.string.teleport_milestone_arrive, 90, Icons.Filled.Explore),
)

@StringRes
private fun teleportMaturityLabelResId(rating: MaturityRating): Int = when (rating) {
    MaturityRating.GENERAL -> R.string.settings_maturity_option_general
    MaturityRating.MODERATE -> R.string.settings_maturity_option_moderate
    MaturityRating.ADULT -> R.string.settings_maturity_option_adult
}

@StringRes
internal fun teleportFailureReasonResId(reasonCode: String?): Int? = when (reasonCode) {
    TeleportMessages.CODE_NO_HOST -> R.string.teleport_error_no_host
    TeleportMessages.CODE_INVALID_TELEPORT -> R.string.teleport_error_invalid_tport
    TeleportMessages.CODE_LANDMARK_NOT_FOUND -> R.string.teleport_error_landmark_not_found
    TeleportMessages.CODE_REGION_FULL -> R.string.teleport_error_region_full
    TeleportMessages.CODE_PARCEL_FULL -> R.string.teleport_error_parcel_full
    TeleportMessages.CODE_REGION_RESTARTING -> R.string.teleport_error_region_restarting
    TeleportMessages.CODE_ACCESS_DENIED -> R.string.teleport_error_access_denied
    TeleportMessages.CODE_MATURITY_RESTRICTED -> R.string.teleport_error_maturity_restricted
    TeleportMessages.CODE_PAYMENT_INFO_REQUIRED -> R.string.teleport_error_payment_info_required
    TeleportMessages.CODE_IN_PROGRESS -> R.string.teleport_error_in_progress
    TeleportMessages.CODE_CANCELLED -> R.string.teleport_error_cancelled
    TeleportMessages.CODE_NO_RESPONSE -> R.string.teleport_error_no_response
    TeleportMessages.CODE_COULDNT_START -> R.string.teleport_error_couldnt_start
    TeleportMessages.CODE_TOO_MANY_REQUESTS -> R.string.teleport_error_too_many_requests
    TeleportMessages.CODE_NO_HOME -> R.string.teleport_error_no_home
    TeleportMessages.CODE_CANNOT_TELEPORT_SITTING -> R.string.teleport_error_sitting
    else -> null
}

internal fun localizedTeleportFailureNotice(
    context: Context,
    reasonCode: String?,
    fallbackText: String,
): String {
    val reasonRes = teleportFailureReasonResId(reasonCode) ?: return fallbackText
    return context.getString(R.string.teleport_failed_with_reason, context.getString(reasonRes))
}

object TeleportBannerTransitionDefaults {
    const val ENTER_FADE_DURATION_MS = 200
    const val EXIT_FADE_DURATION_MS = 260

    fun shouldShowBanner(state: TeleportSessionState?): Boolean = state != null && (
        state.presentationMode != TeleportPresentationMode.SILENT_LOCAL ||
            state.phase == TeleportPhase.FAILED
        )

    fun silentLocalAnnouncement(context: Context, state: TeleportSessionState?): String? = silentLocalAnnouncement(
        state,
        currentRegion = context.getString(R.string.teleport_current_region),
    ) { resId, target -> context.getString(resId, target) }

    fun silentLocalAnnouncement(
        state: TeleportSessionState?,
        currentRegion: String,
        format: (Int, String) -> String,
    ): String? {
        if (state == null) return null
        if (state.presentationMode != TeleportPresentationMode.SILENT_LOCAL) return null
        if (state.phase == TeleportPhase.FAILED || state.phase == TeleportPhase.CANCELLED) return null
        val target = state.regionName?.takeIf { it.isNotBlank() }
            ?: state.destination.takeIf { it.isNotBlank() }
            ?: currentRegion
        return when (state.phase) {
            TeleportPhase.COMPLETED -> format(R.string.teleport_arrived_at, target)
            TeleportPhase.ARRIVING -> format(R.string.teleport_arriving_at, target)
            else -> state.statusText.ifBlank { format(R.string.teleport_within_region, target) }
        }
    }

    fun enterTransition(motion: ResolvedMotionTokens): EnterTransition = if (motion.isMotionCollapsed) {
        EnterTransition.None
    } else {
        slideInVertically(
            animationSpec = motion.settleSpec(),
            initialOffsetY = { fullHeight -> -fullHeight },
        ) + fadeIn(animationSpec = motion.fadeInSpec())
    }

    fun exitTransition(motion: ResolvedMotionTokens): ExitTransition = if (motion.isMotionCollapsed) {
        ExitTransition.None
    } else {
        fadeOut(animationSpec = motion.fadeOutSpec())
    }

    fun enterTransition(reducedMotion: Boolean): EnterTransition = enterTransition(
        MotionResolver.resolve(MotionProfile.STANDARD, reducedMotion = reducedMotion),
    )

    fun exitTransition(reducedMotion: Boolean): ExitTransition = exitTransition(
        MotionResolver.resolve(MotionProfile.STANDARD, reducedMotion = reducedMotion),
    )
}

/**
 * Lightweight, non-blocking top status banner for cross-region teleport transitions
 * (Aurora-Viewer fast-teleport model).
 *
 * - Same-region jumps (`TeleportPresentationMode.SILENT_LOCAL`) render nothing at all so the
 *   3D viewport stays uninterrupted with zero loading screen.
 * - Cross-region transfers (`TeleportPresentationMode.BANNER_REMOTE`) slide in cleanly from the
 *   top with the progress-driven [TeleportCrystalHero] without dimming or blocking interaction, and
 *   dissolve with a smooth fade-out once arrival completes or the banner is dismissed.
 */
@Composable
fun TeleportModalSheet(
    session: ViewerSession,
    modifier: Modifier = Modifier,
    recentLocations: List<TeleportHistoryEntry> = emptyList(),
    onSelectRecentLocation: (TeleportHistoryEntry) -> Unit = { entry -> session.teleportToHistoryEntry(entry) },
    onClearRecentHistory: (() -> Unit)? = null,
    onRaiseMaturityAndRetry: (() -> Unit)? = null,
    onOpenMaturitySettings: (() -> Unit)? = null,
) {
    val teleportState by session.teleportSession.collectAsState()
    val accountMaturity by session.accountMaturity.collectAsState()
    val mapBlocks by session.mapBlocks.collectAsState()
    val mapBlocksFetchedAtMs by session.mapBlocksFetchedAtMs.collectAsState()
    val shouldShow = TeleportBannerTransitionDefaults.shouldShowBanner(teleportState)
    var lastTeleport by remember { mutableStateOf<TeleportSessionState?>(null) }
    if (shouldShow && teleportState != null) {
        lastTeleport = teleportState
    }

    val reducedMotion = rememberReducedMotionEnabled()
    val themeMotion = LocalLinkpointMotion.current
    val effectiveMotion = if (reducedMotion && !themeMotion.isMotionCollapsed) {
        themeMotion.collapsed()
    } else {
        themeMotion
    }
    val announcementContext = LocalizedContextProvider.wrap(LocalContext.current)
    val silentLocalAnnouncement = TeleportBannerTransitionDefaults.silentLocalAnnouncement(announcementContext, teleportState).orEmpty()

    TransitionPoliteAnnouncer(
        announcement = silentLocalAnnouncement,
        modifier = Modifier.testTag("teleport_silent_local_announcement"),
    )

    AnimatedVisibility(
        visible = shouldShow,
        enter = TeleportBannerTransitionDefaults.enterTransition(effectiveMotion),
        exit = TeleportBannerTransitionDefaults.exitTransition(effectiveMotion),
        label = "teleport_banner_visibility",
        modifier = modifier.fillMaxWidth(),
    ) {
        val activeTeleport = lastTeleport ?: return@AnimatedVisibility
        TeleportModalSheetContent(
            teleport = activeTeleport,
            onRetry = { session.retryTeleport() },
            onRetryHome = { session.teleportHome() },
            onCancel = { session.cancelTeleportSession() },
            recentLocations = recentLocations,
            onSelectRecentLocation = onSelectRecentLocation,
            onClearRecentHistory = onClearRecentHistory,
            mapBlocks = mapBlocks,
            mapBlocksFetchedAtMs = mapBlocksFetchedAtMs,
            reducedMotion = reducedMotion,
            accountMaturity = accountMaturity,
            onRaiseMaturityAndRetry = onRaiseMaturityAndRetry,
            onOpenMaturitySettings = onOpenMaturitySettings,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TeleportModalSheetContent(
    teleport: TeleportSessionState,
    onRetry: () -> Unit,
    onRetryHome: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    recentLocations: List<TeleportHistoryEntry> = emptyList(),
    onSelectRecentLocation: (TeleportHistoryEntry) -> Unit = {},
    onClearRecentHistory: (() -> Unit)? = null,
    mapBlocks: Map<Pair<Int, Int>, MapBlockInfo> = emptyMap(),
    mapBlocksFetchedAtMs: Long = 0L,
    reducedMotion: Boolean = false,
    accountMaturity: AccountMaturityState = AccountMaturityState(),
    onRaiseMaturityAndRetry: (() -> Unit)? = null,
    onOpenMaturitySettings: (() -> Unit)? = null,
) {
    val isFailed = teleport.phase == TeleportPhase.FAILED
    val localizedFailureReason = if (isFailed) {
        teleportFailureReasonResId(teleport.reasonCode)?.let { stringResource(it) }
    } else {
        null
    }
    val statusDisplayText = if (localizedFailureReason != null) {
        stringResource(R.string.teleport_failed_with_reason, localizedFailureReason)
    } else {
        teleport.statusText.ifBlank {
            if (isFailed) stringResource(R.string.teleport_transfer_failed) else stringResource(R.string.teleport_connecting_destination)
        }
    }
    val failureAnnouncement = localizedFailureReason ?: teleport.error ?: teleport.statusText
    val percent = teleport.stepPercent.coerceIn(0, 100)
    var historyExpanded by rememberSaveable(teleport.attemptId) { mutableStateOf(false) }
    val themeMotion = LocalLinkpointMotion.current
    val effectiveMotion = if (reducedMotion && !themeMotion.isMotionCollapsed) {
        themeMotion.collapsed()
    } else {
        themeMotion
    }
    val animatedProgress by animateFloatAsState(
        targetValue = (percent / 100f).coerceIn(0f, 1f),
        animationSpec = effectiveMotion.reflowSpec(),
        label = "teleportBannerProgress",
    )
    val cs = MaterialTheme.colorScheme
    val errColor = cs.error

    Box(
        modifier = modifier
            .fillMaxWidth()
            .safeTopBarPadding()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        val failedPaneTitle = stringResource(R.string.world_map_teleport_failed)
        val progressPaneTitle = stringResource(R.string.teleport_progress_cd)
        Surface(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .semantics { paneTitle = if (isFailed) failedPaneTitle else progressPaneTitle }
                .testTag("teleport_status_banner"),
            shape = MaterialTheme.shapes.medium,
            color = if (isFailed) cs.errorContainer.copy(alpha = 0.96f) else cs.surfaceContainerHigh.copy(alpha = 0.94f), // guardrail-allow-container-alpha: near-opaque HUD overlay chrome
            contentColor = if (isFailed) cs.onErrorContainer else cs.onSurface,
            tonalElevation = 6.dp,
            shadowElevation = 6.dp,
            border = BorderStroke(
                width = 1.dp,
                color = if (isFailed) errColor else cs.primary.copy(alpha = 0.55f),
            ),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = if (isFailed) {
                            errColor.copy(alpha = 0.14f)
                        } else {
                            cs.surfaceContainerHighest.copy(alpha = 0.72f)
                        },
                        border = BorderStroke(
                            width = 1.dp,
                            color = (if (isFailed) errColor else cs.primary).copy(alpha = 0.28f),
                        ),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .padding(2.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            TeleportCrystalHero(
                                stepPercent = percent.toFloat(),
                                phase = teleport.phase,
                                size = 36.dp,
                                contentDescription = null,
                                modifier = Modifier.testTag("teleport_banner_crystal_hero"),
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        val destLabel = teleport.regionName
                            ?: teleport.destination.ifBlank { stringResource(R.string.world_teleport_destination_fallback) }
                        Text(
                            text = if (isFailed) {
                                stringResource(R.string.world_teleport_failed_destination, destLabel)
                            } else {
                                stringResource(R.string.world_teleporting_to_destination, destLabel)
                            },
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = statusDisplayText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = if (isFailed) cs.onErrorContainer else cs.onSurfaceVariant,
                            ),
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                            modifier = if (isFailed) {
                                Modifier.linkpointAssertiveAlert(
                                    announcement = failureAnnouncement,
                                    mergeDescendants = false,
                                )
                            } else {
                                Modifier.linkpointPoliteStatus()
                            },
                        )
                    }
                    if (!isFailed) {
                        Text(
                            text = "$percent%",
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = FontWeight.Bold,
                                color = cs.primary,
                            ),
                        )
                    }
                    ThemedIconButton(
                        onClick = { historyExpanded = !historyExpanded },
                        colors = IconButtonDefaults.iconButtonColors(
                            contentColor = if (historyExpanded) {
                                cs.primary
                            } else if (isFailed) {
                                cs.onErrorContainer
                            } else {
                                cs.onSurfaceVariant
                            },
                        ),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .minimumInteractiveComponentSize()
                            .testTag("teleport_banner_history_toggle"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.History,
                            contentDescription = if (historyExpanded) {
                                stringResource(R.string.world_teleport_history_hide_cd)
                            } else {
                                stringResource(R.string.world_teleport_history_search_cd)
                            },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    ThemedButton(
                        onClick = onCancel,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                        variant = ThemedButtonVariant.TEXT,
                    ) {
                        Text(
                            text = if (isFailed) {
                                stringResource(R.string.shell_notification_center_dismiss)
                            } else {
                                stringResource(R.string.action_cancel)
                            },
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                }

                Spacer(Modifier.height(6.dp))

                // Compact determinate progress bar
                ThemedLinearTrack(
                    progress = animatedProgress,
                    fillColor = if (isFailed) errColor else cs.primary,
                    height = 6.dp,
                    contentDescription = stringResource(R.string.teleport_progress_cd),
                )

                // Compact milestone chips row (Resolve · Contact · Prepare · Arrive)
                if (!isFailed) {
                    Spacer(Modifier.height(6.dp))
                    val milestoneThresholds = TELEPORT_MILESTONES.map { it.minPercent }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        TELEPORT_MILESTONES.forEachIndexed { index, stage ->
                            val stageLabel = stringResource(stage.labelRes)
                            val reached = percent >= stage.minPercent
                            val milestoneState = AccessibleControlsDefaults.resolveTeleportMilestoneState(
                                milestoneIndex = index,
                                milestoneThresholds = milestoneThresholds,
                                percent = percent,
                                isFailed = false,
                            )
                            val milestoneColors = AccessibleControlsDefaults.resolveTeleportMilestoneColors(
                                reached = reached,
                                isFailed = false,
                                surface = cs.surface,
                                surfaceVariant = cs.surfaceVariant,
                                onSurface = cs.onSurface,
                                onSurfaceVariant = cs.onSurfaceVariant,
                                primary = cs.primary,
                                error = errColor,
                                outlineVariant = cs.outlineVariant,
                            )
                            Row(
                                modifier = Modifier
                                    .semantics(
                                        mergeDescendants = true,
                                        properties = AccessibleControlsDefaults.buildMilestoneSemantics(
                                            label = stageLabel,
                                            state = milestoneState,
                                            description = stringResource(R.string.world_slider_milestone_cd, stageLabel),
                                        ),
                                    ),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = stage.icon,
                                    contentDescription = null,
                                    tint = milestoneColors.iconTint,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = stageLabel,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        fontWeight = if (reached) FontWeight.SemiBold else FontWeight.Normal,
                                        color = milestoneColors.textTint,
                                    ),
                                    textAlign = TextAlign.Start,
                                    maxLines = 2,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                        }
                    }
                } else {
                    val isMaturityRestricted = teleport.reasonCode == TeleportMessages.CODE_MATURITY_RESTRICTED
                    val errorMessage = teleport.error
                    if (!errorMessage.isNullOrBlank() && errorMessage != teleport.statusText) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = errorMessage,
                            style = MaterialTheme.typography.bodySmall.copy(color = cs.onErrorContainer),
                        )
                    }
                    val currentRating = accountMaturity.current
                    if (isMaturityRestricted && currentRating != null) {
                        val currentLabel = stringResource(teleportMaturityLabelResId(currentRating))
                        val maxLabel = accountMaturity.maxAllowed?.let {
                            stringResource(teleportMaturityLabelResId(it))
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = if (maxLabel != null) {
                                stringResource(
                                    R.string.teleport_maturity_account_summary,
                                    currentLabel,
                                    maxLabel,
                                )
                            } else {
                                stringResource(
                                    R.string.teleport_maturity_account_current_only,
                                    currentLabel,
                                )
                            },
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = cs.onErrorContainer.copy(alpha = 0.88f),
                            ),
                            modifier = Modifier.testTag("teleport_maturity_account_summary"),
                        )
                    }
                    if (isMaturityRestricted && !accountMaturity.lastError.isNullOrBlank()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = accountMaturity.lastError.orEmpty(),
                            style = MaterialTheme.typography.bodySmall.copy(color = cs.onErrorContainer),
                            modifier = Modifier.testTag("teleport_maturity_update_error"),
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    ThemedFlowActionRow(
                        horizontalSpacing = 8.dp,
                        verticalSpacing = 8.dp,
                    ) {
                        if (isMaturityRestricted) {
                            if (accountMaturity.canRaise && onRaiseMaturityAndRetry != null) {
                                ThemedButton(
                                    onClick = onRaiseMaturityAndRetry,
                                    enabled = !accountMaturity.updating,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("teleport_maturity_raise_and_retry"),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = cs.primary,
                                        contentColor = cs.onPrimary,
                                    ),
                                ) {
                                    Text(
                                        text = stringResource(
                                            if (accountMaturity.updating) {
                                                R.string.teleport_maturity_raising
                                            } else {
                                                R.string.teleport_maturity_raise_and_retry
                                            },
                                        ),
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                            if (onOpenMaturitySettings != null) {
                                ThemedButton(
                                    onClick = onOpenMaturitySettings,
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("teleport_maturity_settings"),
                                    variant = ThemedButtonVariant.OUTLINED,
                                ) {
                                    Text(
                                        text = stringResource(R.string.teleport_maturity_settings),
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            } else if (!accountMaturity.canRaise || onRaiseMaturityAndRetry == null) {
                                ThemedButton(
                                    onClick = onRetry,
                                    modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = cs.primary,
                                        contentColor = cs.onPrimary,
                                    ),
                                ) {
                                    Text(stringResource(R.string.shell_error_recovery_retry), fontWeight = FontWeight.SemiBold)
                                }
                            }
                        } else {
                            ThemedButton(
                                onClick = onRetry,
                                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = cs.primary,
                                    contentColor = cs.onPrimary,
                                ),
                            ) {
                                Text(stringResource(R.string.shell_error_recovery_retry), fontWeight = FontWeight.SemiBold)
                            }
                        }
                        ThemedButton(
                            onClick = onRetryHome,
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                            variant = ThemedButtonVariant.OUTLINED,
                        ) {
                            Text(stringResource(R.string.shell_login_home), fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                if (historyExpanded) {
                    Spacer(Modifier.height(8.dp))
                }
                SearchableTeleportHistoryDropdown(
                    entries = recentLocations,
                    onSelectEntry = { entry ->
                        historyExpanded = false
                        onSelectRecentLocation(entry)
                    },
                    expanded = historyExpanded,
                    onExpandedChange = { historyExpanded = it },
                    showTrigger = false,
                    onClearHistory = onClearRecentHistory,
                    panelTag = "teleport_banner_history_dropdown",
                    searchTag = "teleport_banner_history_search",
                    itemTagPrefix = "teleport_banner_history_item",
                    mapBlocks = mapBlocks,
                    mapBlocksFetchedAtMs = mapBlocksFetchedAtMs,
                )
            }
        }
    }
}
