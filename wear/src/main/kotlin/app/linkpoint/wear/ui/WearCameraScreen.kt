package app.linkpoint.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TitleCard
import app.linkpoint.core.wear.WearCameraCaptureState
import app.linkpoint.core.wear.WearCameraStatusSnapshot
import app.linkpoint.core.wear.WearCommand
import app.linkpoint.wear.R
import kotlinx.coroutines.delay

@Composable
internal fun WearCameraScreen(
    cameraStatus: WearCameraStatusSnapshot,
    listState: ScalingLazyListState,
    isSending: Boolean,
    feedbackBanner: @Composable () -> Unit,
    onCapture: (WearCommand.CaptureSnapshot) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val norm = cameraStatus.normalized()
    var localCountdown by remember { mutableIntStateOf(0) }

    LaunchedEffect(localCountdown) {
        if (localCountdown > 0) {
            delay(1_000L)
            localCountdown -= 1
        }
    }

    val isCapturing = norm.state == WearCameraCaptureState.CAPTURING || localCountdown > 0

    ScalingLazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag(WearCompanionTestTags.CAMERA_LIST),
        state = listState,
        autoCentering = AutoCenteringParams(itemIndex = 0),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            ListHeader {
                Text(
                    text = stringResource(R.string.wear_camera_title),
                    color = WearStatusPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        item { feedbackBanner() }

        item {
            val statusText = when {
                localCountdown > 0 -> stringResource(R.string.wear_camera_countdown, localCountdown)

                norm.state == WearCameraCaptureState.CAPTURING ->
                    stringResource(R.string.wear_camera_capturing)

                norm.state == WearCameraCaptureState.SAVED ->
                    stringResource(
                        R.string.wear_camera_saved,
                        norm.fileName ?: stringResource(R.string.wear_region_unknown),
                    )

                norm.state == WearCameraCaptureState.ERROR ->
                    norm.errorMessage ?: stringResource(R.string.wear_camera_error_viewport)

                else -> stringResource(R.string.wear_camera_ready_hint)
            }
            val statusColor = when {
                localCountdown > 0 || norm.state == WearCameraCaptureState.CAPTURING -> WearStatusPalette.Away
                norm.state == WearCameraCaptureState.SAVED -> WearStatusPalette.Online
                norm.state == WearCameraCaptureState.ERROR -> WearStatusPalette.Error
                else -> WearStatusPalette.TextSecondary
            }

            TitleCard(
                onClick = {},
                enabled = false,
                backgroundPainter = ColorPainter(WearStatusPalette.CardSurface),
                contentColor = statusColor,
                titleColor = WearStatusPalette.TextPrimary,
                title = {
                    Text(
                        text = stringResource(R.string.wear_camera_title),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(WearCompanionTestTags.CAMERA_STATUS_CARD),
            ) {
                Text(
                    text = statusText,
                    color = statusColor,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        item {
            Chip(
                onClick = {
                    localCountdown = 0
                    onCapture(WearCommand.CaptureSnapshot(countdownSeconds = 0))
                },
                enabled = !isSending && !isCapturing,
                colors = ChipDefaults.primaryChipColors(),
                label = {
                    Text(
                        text = stringResource(R.string.wear_camera_take_snapshot),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(WearCompanionTestTags.CAMERA_SHUTTER_CHIP),
            )
        }

        item {
            Chip(
                onClick = {
                    localCountdown = 3
                    onCapture(WearCommand.CaptureSnapshot(countdownSeconds = 3))
                },
                enabled = !isSending && !isCapturing,
                colors = ChipDefaults.secondaryChipColors(),
                label = {
                    Text(
                        text = stringResource(R.string.wear_camera_timer_3s),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(WearCompanionTestTags.CAMERA_TIMER_CHIP),
            )
        }

        item {
            CompactChip(
                onClick = onBack,
                colors = ChipDefaults.secondaryChipColors(),
                label = {
                    Text(
                        text = stringResource(R.string.wear_action_back),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(WearCompanionTestTags.BACK_CHIP),
            )
        }
    }
}
