package app.linkpoint.wear.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.material.Vignette
import androidx.wear.compose.material.VignettePosition
import androidx.wear.compose.material.dialog.Alert
import androidx.wear.compose.material.dialog.Dialog
import app.linkpoint.core.wear.WearCameraStatusSnapshot
import app.linkpoint.core.wear.WearCommand
import app.linkpoint.core.wear.WearImUnreadSnapshot
import app.linkpoint.core.wear.WearPresenceSnapshot
import app.linkpoint.core.wear.WearRadarSnapshot
import app.linkpoint.core.wear.WearRoutinesSnapshot
import app.linkpoint.wear.R
import app.linkpoint.wear.data.WearCommandResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class WearDestination {
    OVERVIEW,
    IM,
    RADAR,
    ROUTINES,
    CAMERA,
}

object WearCompanionTestTags {
    const val CONTROLS_LIST = "wear_controls_list"
    const val REGION_CARD = "wear_region_card"
    const val STATUS_BADGE = "wear_status_badge"
    const val COMMAND_FEEDBACK_BANNER = "wear_command_feedback_banner"
    const val COMMAND_RETRY_CHIP = "wear_command_retry_chip"
    const val VOICE_MUTE_CHIP = "wear_voice_mute_chip"
    const val AWAY_CHIP = "wear_away_chip"
    const val BUSY_CHIP = "wear_busy_chip"
    const val TELEPORT_HOME_CHIP = "wear_teleport_home_chip"
    const val SYNC_CHIP = "wear_sync_chip"
    const val TELEPORT_CONFIRM_DIALOG = "wear_teleport_confirm_dialog"
    const val TELEPORT_CONFIRM_YES = "wear_teleport_confirm_yes"
    const val TELEPORT_CONFIRM_CANCEL = "wear_teleport_confirm_cancel"

    const val NAV_IM_CHIP = "wear_nav_im_chip"
    const val NAV_RADAR_CHIP = "wear_nav_radar_chip"
    const val NAV_ROUTINES_CHIP = "wear_nav_routines_chip"
    const val NAV_CAMERA_CHIP = "wear_nav_camera_chip"
    const val BACK_CHIP = "wear_back_chip"

    const val IM_LIST = "wear_im_list"
    const val IM_EMPTY_TEXT = "wear_im_empty_text"
    const val IM_THREAD_PREFIX = "wear_im_thread_"
    const val IM_DICTATE_CHIP = "wear_im_dictate_chip"
    const val IM_CANNED_CHIP_PREFIX = "wear_im_canned_"

    const val RADAR_LIST = "wear_radar_list"
    const val RADAR_EMPTY_TEXT = "wear_radar_empty_text"
    const val RADAR_ITEM_PREFIX = "wear_radar_item_"

    const val ROUTINES_LIST = "wear_routines_list"
    const val ROUTINES_STATUS_CARD = "wear_routines_status_card"
    const val ROUTINES_STOP_CHIP = "wear_routines_stop_chip"
    const val ROUTINES_EMPTY_TEXT = "wear_routines_empty_text"
    const val ROUTINE_ITEM_PREFIX = "wear_routine_item_"

    const val CAMERA_LIST = "wear_camera_list"
    const val CAMERA_STATUS_CARD = "wear_camera_status_card"
    const val CAMERA_SHUTTER_CHIP = "wear_camera_shutter_chip"
    const val CAMERA_TIMER_CHIP = "wear_camera_timer_chip"
}

private const val SENT_FEEDBACK_DURATION_MS = 2_500L

internal sealed interface WearCommandFeedback {
    data class Sending(val command: WearCommand) : WearCommandFeedback

    data class Sent(val command: WearCommand) : WearCommandFeedback

    data class Failed(
        val command: WearCommand,
        val result: WearCommandResult,
    ) : WearCommandFeedback
}

@Composable
internal fun WearCommandFeedbackBanner(
    feedback: WearCommandFeedback?,
    onRetry: (WearCommand) -> Unit,
) {
    when (feedback) {
        is WearCommandFeedback.Sending -> {
            Text(
                text = stringResource(R.string.wear_command_sending),
                color = WearStatusPalette.TextSecondary,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(WearCompanionTestTags.COMMAND_FEEDBACK_BANNER),
            )
        }

        is WearCommandFeedback.Sent -> {
            Text(
                text = stringResource(R.string.wear_command_sent),
                color = WearStatusPalette.Online,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(WearCompanionTestTags.COMMAND_FEEDBACK_BANNER),
            )
        }

        is WearCommandFeedback.Failed -> {
            val errorText = when (feedback.result) {
                WearCommandResult.NoConnectedPhone ->
                    stringResource(R.string.wear_command_error_no_phone)

                WearCommandResult.Sent,
                is WearCommandResult.Failed,
                -> stringResource(R.string.wear_command_error_failed)
            }
            Chip(
                onClick = { onRetry(feedback.command) },
                colors = ChipDefaults.chipColors(
                    backgroundColor = WearStatusPalette.Danger,
                    contentColor = WearStatusPalette.TextPrimary,
                    secondaryContentColor = WearStatusPalette.TextPrimary,
                ),
                label = {
                    Text(
                        text = errorText,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                secondaryLabel = {
                    Text(
                        text = stringResource(R.string.wear_command_tap_to_retry),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(WearCompanionTestTags.COMMAND_RETRY_CHIP),
            )
        }

        null -> Unit
    }
}

/**
 * Wear Compose interactive companion screen supporting both round and square watch viewports.
 *
 * Hosts the presence overview and quick-controls plus interactive views for unread IM quick-reply,
 * nearby avatar radar, Quick Routines execution, and remote 3D camera shutter.
 */
@Composable
fun WearCompanionScreen(
    snapshot: WearPresenceSnapshot,
    onCommand: suspend (WearCommand) -> WearCommandResult,
    modifier: Modifier = Modifier,
    unreadIms: WearImUnreadSnapshot = WearImUnreadSnapshot.EMPTY,
    nearbyRadar: WearRadarSnapshot = WearRadarSnapshot.EMPTY,
    routines: WearRoutinesSnapshot = WearRoutinesSnapshot.EMPTY,
    cameraStatus: WearCameraStatusSnapshot = WearCameraStatusSnapshot.IDLE,
    initialDestination: WearDestination = WearDestination.OVERVIEW,
) {
    val norm = snapshot.normalized()
    var destination by rememberSaveable { mutableStateOf(initialDestination) }
    val listState = key(destination) { rememberScalingLazyListState() }
    val scope = rememberCoroutineScope()
    var showTeleportConfirm by rememberSaveable { mutableStateOf(false) }
    var commandFeedback by remember { mutableStateOf<WearCommandFeedback?>(null) }

    val inFlightCommand = (commandFeedback as? WearCommandFeedback.Sending)?.command
    val isSending = inFlightCommand != null

    fun dispatchCommand(command: WearCommand) {
        if (commandFeedback is WearCommandFeedback.Sending) return
        commandFeedback = WearCommandFeedback.Sending(command)
        val _ = scope.launch {
            val result = try {
                onCommand(command)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                WearCommandResult.Failed(error.message)
            }
            commandFeedback = when (result) {
                WearCommandResult.Sent -> WearCommandFeedback.Sent(command)

                WearCommandResult.NoConnectedPhone,
                is WearCommandResult.Failed,
                -> WearCommandFeedback.Failed(command, result)
            }
        }
    }

    LaunchedEffect(commandFeedback) {
        when (commandFeedback) {
            is WearCommandFeedback.Sent -> {
                delay(SENT_FEEDBACK_DURATION_MS)
                commandFeedback = null
            }

            is WearCommandFeedback.Failed -> {
                listState.animateScrollToItem(1)
            }

            is WearCommandFeedback.Sending,
            null,
            -> Unit
        }
    }

    val feedbackBanner: @Composable () -> Unit = {
        WearCommandFeedbackBanner(
            feedback = commandFeedback,
            onRetry = ::dispatchCommand,
        )
    }

    MaterialTheme {
        Scaffold(
            modifier = modifier.fillMaxSize(),
            timeText = { TimeText() },
            vignette = { Vignette(vignettePosition = VignettePosition.TopAndBottom) },
            positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
        ) {
            when (destination) {
                WearDestination.OVERVIEW -> {
                    WearOverviewScreen(
                        norm = norm,
                        unreadIms = unreadIms,
                        nearbyRadar = nearbyRadar,
                        routines = routines,
                        listState = listState,
                        commandFeedback = commandFeedback,
                        inFlightCommand = inFlightCommand,
                        isSending = isSending,
                        onCommand = ::dispatchCommand,
                        onNavigate = { destination = it },
                        onRequestTeleportHome = { showTeleportConfirm = true },
                    )
                }

                WearDestination.IM -> {
                    WearImReplyScreen(
                        unreadIms = unreadIms,
                        listState = listState,
                        isSending = isSending,
                        feedbackBanner = feedbackBanner,
                        onSendReply = ::dispatchCommand,
                        onBack = { destination = WearDestination.OVERVIEW },
                    )
                }

                WearDestination.RADAR -> {
                    WearRadarScreen(
                        radar = nearbyRadar,
                        listState = listState,
                        onBack = { destination = WearDestination.OVERVIEW },
                    )
                }

                WearDestination.ROUTINES -> {
                    WearRoutinesScreen(
                        routinesSnapshot = routines,
                        listState = listState,
                        isSending = isSending,
                        feedbackBanner = feedbackBanner,
                        onRunRoutine = ::dispatchCommand,
                        onStopRoutine = { dispatchCommand(WearCommand.StopQuickRoutine) },
                        onBack = { destination = WearDestination.OVERVIEW },
                    )
                }

                WearDestination.CAMERA -> {
                    WearCameraScreen(
                        cameraStatus = cameraStatus,
                        listState = listState,
                        isSending = isSending,
                        feedbackBanner = feedbackBanner,
                        onCapture = ::dispatchCommand,
                        onBack = { destination = WearDestination.OVERVIEW },
                    )
                }
            }

            Dialog(
                showDialog = showTeleportConfirm,
                onDismissRequest = { showTeleportConfirm = false },
            ) {
                Alert(
                    modifier = Modifier.testTag(WearCompanionTestTags.TELEPORT_CONFIRM_DIALOG),
                    title = {
                        Text(
                            text = stringResource(R.string.wear_teleport_confirm_title),
                            textAlign = TextAlign.Center,
                        )
                    },
                    message = {
                        Text(
                            text = stringResource(R.string.wear_teleport_confirm_body),
                            textAlign = TextAlign.Center,
                        )
                    },
                    content = {
                        item {
                            CompactChip(
                                onClick = {
                                    showTeleportConfirm = false
                                    dispatchCommand(WearCommand.TeleportHome)
                                },
                                colors = ChipDefaults.chipColors(backgroundColor = WearStatusPalette.Danger),
                                label = {
                                    Text(
                                        text = stringResource(R.string.wear_action_confirm_tp),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag(WearCompanionTestTags.TELEPORT_CONFIRM_YES),
                            )
                        }
                        item {
                            CompactChip(
                                onClick = { showTeleportConfirm = false },
                                colors = ChipDefaults.secondaryChipColors(),
                                label = {
                                    Text(
                                        text = stringResource(R.string.wear_action_cancel),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag(WearCompanionTestTags.TELEPORT_CONFIRM_CANCEL),
                            )
                        }
                    },
                )
            }
        }
    }
}
