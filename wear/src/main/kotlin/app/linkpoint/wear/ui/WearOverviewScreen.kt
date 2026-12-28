package app.linkpoint.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TitleCard
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.wear.WearCommand
import app.linkpoint.core.wear.WearImUnreadSnapshot
import app.linkpoint.core.wear.WearPresenceSnapshot
import app.linkpoint.core.wear.WearRadarSnapshot
import app.linkpoint.core.wear.WearRoutineRunState
import app.linkpoint.core.wear.WearRoutinesSnapshot
import app.linkpoint.wear.R

@Composable
internal fun WearOverviewScreen(
    norm: WearPresenceSnapshot,
    unreadIms: WearImUnreadSnapshot,
    nearbyRadar: WearRadarSnapshot,
    routines: WearRoutinesSnapshot,
    listState: ScalingLazyListState,
    commandFeedback: WearCommandFeedback?,
    inFlightCommand: WearCommand?,
    isSending: Boolean,
    onCommand: (WearCommand) -> Unit,
    onNavigate: (WearDestination) -> Unit,
    onRequestTeleportHome: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val unreadThreads = unreadIms.normalized().threads
    val nearbyAvatars = nearbyRadar.normalized().avatars
    val normRoutines = routines.normalized()

    ScalingLazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag(WearCompanionTestTags.CONTROLS_LIST),
        state = listState,
        autoCentering = AutoCenteringParams(itemIndex = 0),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            val statusLabel = when {
                !norm.connected -> stringResource(R.string.wear_presence_offline)
                norm.presenceStatus == PresenceStatus.AWAY -> stringResource(R.string.wear_presence_away)
                norm.presenceStatus == PresenceStatus.BUSY -> stringResource(R.string.wear_presence_busy)
                else -> stringResource(R.string.wear_presence_online)
            }
            val statusColor = WearStatusPalette.statusColor(norm.connected, norm.presenceStatus)
            val regionTitle = if (norm.connected) {
                norm.regionName?.let { isolateWearDynamicName(it) }
                    ?: stringResource(R.string.wear_region_unknown)
            } else {
                stringResource(R.string.wear_presence_offline)
            }

            TitleCard(
                onClick = { onCommand(WearCommand.RequestSync) },
                enabled = !isSending,
                backgroundPainter = ColorPainter(WearStatusPalette.CardSurface),
                contentColor = WearStatusPalette.TextSecondary,
                titleColor = WearStatusPalette.TextPrimary,
                timeColor = statusColor,
                title = {
                    Text(
                        text = regionTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                time = {
                    Text(
                        text = statusLabel,
                        color = statusColor,
                        maxLines = 1,
                        modifier = Modifier.testTag(WearCompanionTestTags.STATUS_BADGE),
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(WearCompanionTestTags.REGION_CARD),
            ) {
                if (norm.connected) {
                    val friendsText = pluralStringResource(
                        R.plurals.wear_friends_count,
                        norm.onlineFriendsCount,
                        norm.onlineFriendsCount,
                    )
                    val summary = if (norm.unreadImCount > 0) {
                        val imText = stringResource(R.string.wear_unread_im_count, norm.unreadImCount)
                        "$friendsText · $imText"
                    } else {
                        friendsText
                    }
                    Text(
                        text = summary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    Text(
                        text = stringResource(R.string.wear_status_disconnected_hint),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        if (commandFeedback != null) {
            item {
                WearCommandFeedbackBanner(
                    feedback = commandFeedback,
                    onRetry = onCommand,
                )
            }
        }

        if (norm.connected) {
            item {
                val voiceLabel = when {
                    !norm.voiceActive -> stringResource(R.string.wear_voice_off)
                    norm.voiceMuted -> stringResource(R.string.wear_voice_muted)
                    else -> stringResource(R.string.wear_voice_live)
                }
                val voiceSecondary = when {
                    inFlightCommand == WearCommand.ToggleVoiceMute ->
                        stringResource(R.string.wear_command_sending)

                    !norm.voiceActive -> null

                    norm.voiceMuted -> stringResource(R.string.wear_action_unmute)

                    else -> stringResource(R.string.wear_action_mute)
                }
                val voiceColors = when {
                    !norm.voiceActive -> ChipDefaults.secondaryChipColors()
                    norm.voiceMuted -> ChipDefaults.chipColors(backgroundColor = WearStatusPalette.VoiceMuted)
                    else -> ChipDefaults.chipColors(backgroundColor = WearStatusPalette.VoiceLive)
                }
                Chip(
                    onClick = { onCommand(WearCommand.ToggleVoiceMute) },
                    enabled = norm.voiceActive && !isSending,
                    colors = voiceColors,
                    label = {
                        Text(
                            text = voiceLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    secondaryLabel = voiceSecondary?.let { hint ->
                        {
                            Text(
                                text = hint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(WearCompanionTestTags.VOICE_MUTE_CHIP),
                )
            }

            item {
                val isAway = norm.presenceStatus == PresenceStatus.AWAY
                val awayTarget = if (isAway) PresenceStatus.ONLINE else PresenceStatus.AWAY
                val awayCommand = WearCommand.SetPresence(awayTarget)
                val awaySecondary = if (inFlightCommand == awayCommand) {
                    stringResource(R.string.wear_command_sending)
                } else {
                    null
                }
                Chip(
                    onClick = { onCommand(awayCommand) },
                    enabled = !isSending,
                    colors = if (isAway) {
                        ChipDefaults.chipColors(
                            backgroundColor = WearStatusPalette.Away,
                            contentColor = WearStatusPalette.TextOnAmber,
                            secondaryContentColor = WearStatusPalette.TextOnAmber,
                        )
                    } else {
                        ChipDefaults.secondaryChipColors()
                    },
                    label = {
                        Text(
                            text = if (isAway) {
                                stringResource(R.string.wear_action_online)
                            } else {
                                stringResource(R.string.wear_action_away)
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    secondaryLabel = awaySecondary?.let { hint ->
                        {
                            Text(
                                text = hint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(WearCompanionTestTags.AWAY_CHIP),
                )
            }

            item {
                val isBusy = norm.presenceStatus == PresenceStatus.BUSY
                val busyTarget = if (isBusy) PresenceStatus.ONLINE else PresenceStatus.BUSY
                val busyCommand = WearCommand.SetPresence(busyTarget)
                val busySecondary = if (inFlightCommand == busyCommand) {
                    stringResource(R.string.wear_command_sending)
                } else {
                    null
                }
                Chip(
                    onClick = { onCommand(busyCommand) },
                    enabled = !isSending,
                    colors = if (isBusy) {
                        ChipDefaults.chipColors(
                            backgroundColor = WearStatusPalette.Busy,
                            contentColor = WearStatusPalette.TextOnAmber,
                            secondaryContentColor = WearStatusPalette.TextOnAmber,
                        )
                    } else {
                        ChipDefaults.secondaryChipColors()
                    },
                    label = {
                        Text(
                            text = if (isBusy) {
                                stringResource(R.string.wear_action_online)
                            } else {
                                stringResource(R.string.wear_action_busy)
                            },
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    secondaryLabel = busySecondary?.let { hint ->
                        {
                            Text(
                                text = hint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(WearCompanionTestTags.BUSY_CHIP),
                )
            }

            item {
                val unreadCount = unreadThreads.sumOf { it.unreadCount }.coerceAtLeast(norm.unreadImCount)
                val imSummary = if (unreadCount > 0) {
                    pluralStringResource(R.plurals.wear_nav_im_unread_summary, unreadCount, unreadCount)
                } else {
                    null
                }
                Chip(
                    onClick = { onNavigate(WearDestination.IM) },
                    colors = ChipDefaults.secondaryChipColors(),
                    label = {
                        Text(
                            text = stringResource(R.string.wear_nav_im_reply),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    secondaryLabel = imSummary?.let { summary ->
                        {
                            Text(
                                text = summary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(WearCompanionTestTags.NAV_IM_CHIP),
                )
            }

            item {
                val radarSummary = if (nearbyAvatars.isNotEmpty()) {
                    pluralStringResource(
                        R.plurals.wear_nav_radar_count_summary,
                        nearbyAvatars.size,
                        nearbyAvatars.size,
                    )
                } else {
                    null
                }
                Chip(
                    onClick = { onNavigate(WearDestination.RADAR) },
                    colors = ChipDefaults.secondaryChipColors(),
                    label = {
                        Text(
                            text = stringResource(R.string.wear_nav_radar),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    secondaryLabel = radarSummary?.let { summary ->
                        {
                            Text(
                                text = summary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(WearCompanionTestTags.NAV_RADAR_CHIP),
                )
            }

            item {
                val routinesSummary = when {
                    normRoutines.runState == WearRoutineRunState.RUNNING ->
                        stringResource(
                            R.string.wear_routines_running,
                            normRoutines.stepIndex.coerceAtLeast(1),
                            normRoutines.totalSteps.coerceAtLeast(1),
                        )

                    normRoutines.routines.isNotEmpty() ->
                        pluralStringResource(
                            R.plurals.wear_nav_routines_count_summary,
                            normRoutines.routines.size,
                            normRoutines.routines.size,
                        )

                    else -> null
                }
                Chip(
                    onClick = { onNavigate(WearDestination.ROUTINES) },
                    colors = ChipDefaults.secondaryChipColors(),
                    label = {
                        Text(
                            text = stringResource(R.string.wear_nav_routines),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    secondaryLabel = routinesSummary?.let { summary ->
                        {
                            Text(
                                text = summary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(WearCompanionTestTags.NAV_ROUTINES_CHIP),
                )
            }

            item {
                Chip(
                    onClick = { onNavigate(WearDestination.CAMERA) },
                    colors = ChipDefaults.secondaryChipColors(),
                    label = {
                        Text(
                            text = stringResource(R.string.wear_nav_camera),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(WearCompanionTestTags.NAV_CAMERA_CHIP),
                )
            }

            item {
                val tpSecondary = if (inFlightCommand == WearCommand.TeleportHome) {
                    stringResource(R.string.wear_command_sending)
                } else {
                    null
                }
                Chip(
                    onClick = onRequestTeleportHome,
                    enabled = !isSending,
                    colors = ChipDefaults.chipColors(backgroundColor = WearStatusPalette.Danger),
                    label = {
                        Text(
                            text = stringResource(R.string.wear_action_teleport_home),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    secondaryLabel = tpSecondary?.let { hint ->
                        {
                            Text(
                                text = hint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(WearCompanionTestTags.TELEPORT_HOME_CHIP),
                )
            }
        } else {
            item {
                val syncSecondary = if (inFlightCommand == WearCommand.RequestSync) {
                    stringResource(R.string.wear_command_sending)
                } else {
                    null
                }
                Chip(
                    onClick = { onCommand(WearCommand.RequestSync) },
                    enabled = !isSending,
                    colors = ChipDefaults.primaryChipColors(),
                    label = {
                        Text(
                            text = stringResource(R.string.wear_action_sync),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    secondaryLabel = syncSecondary?.let { hint ->
                        {
                            Text(
                                text = hint,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(WearCompanionTestTags.SYNC_CHIP),
                )
            }
        }
    }
}
