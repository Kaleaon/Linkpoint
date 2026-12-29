package app.linkpoint.wear.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.AutoCenteringParams
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListState
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.CompactChip
import androidx.wear.compose.material.ListHeader
import androidx.wear.compose.material.Text
import app.linkpoint.core.wear.WearRadarSnapshot
import app.linkpoint.wear.R
import kotlin.math.roundToInt

@Composable
internal fun WearRadarScreen(
    radar: WearRadarSnapshot,
    listState: ScalingLazyListState,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val avatars = radar.normalized().avatars

    ScalingLazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag(WearCompanionTestTags.RADAR_LIST),
        state = listState,
        autoCentering = AutoCenteringParams(itemIndex = 0),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            ListHeader {
                Text(
                    text = stringResource(R.string.wear_radar_title),
                    color = WearStatusPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (avatars.isEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.wear_radar_empty),
                    color = WearStatusPalette.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(WearCompanionTestTags.RADAR_EMPTY_TEXT),
                )
            }
        } else {
            items(avatars, key = { it.id }) { avatar ->
                val distanceLabel = avatar.distanceMeters?.let { meters ->
                    stringResource(R.string.wear_radar_distance_m, meters.roundToInt())
                } ?: stringResource(R.string.wear_region_unknown)

                Chip(
                    onClick = {},
                    enabled = false,
                    colors = ChipDefaults.secondaryChipColors(),
                    label = {
                        Text(
                            text = avatar.displayName,
                            color = WearStatusPalette.TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    secondaryLabel = {
                        Text(
                            text = distanceLabel,
                            color = WearStatusPalette.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("${WearCompanionTestTags.RADAR_ITEM_PREFIX}${avatar.id}"),
                )
            }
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
