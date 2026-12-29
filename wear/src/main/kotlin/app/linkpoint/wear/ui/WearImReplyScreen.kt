package app.linkpoint.wear.ui

import android.app.RemoteInput
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.ColorPainter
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
import androidx.wear.compose.material.TitleCard
import app.linkpoint.core.wear.WearCommand
import app.linkpoint.core.wear.WearImPreview
import app.linkpoint.core.wear.WearImUnreadSnapshot
import app.linkpoint.wear.R

private const val REMOTE_INPUT_KEY = "linkpoint_wear_im_reply"
private const val ACTION_REMOTE_INPUT = "android.support.wearable.input.action.REMOTE_INPUT"
private const val EXTRA_REMOTE_INPUTS = "android.support.wearable.input.extra.REMOTE_INPUTS"

internal fun buildImReplyRemoteInputIntent(promptLabel: String): Intent {
    val remoteInput = RemoteInput.Builder(REMOTE_INPUT_KEY)
        .setLabel(promptLabel)
        .build()
    return Intent(ACTION_REMOTE_INPUT).apply {
        putExtra(EXTRA_REMOTE_INPUTS, arrayOf(remoteInput))
    }
}

internal fun extractImReplyText(resultData: Intent?): String? {
    val bundle = resultData?.let { RemoteInput.getResultsFromIntent(it) } ?: return null
    return bundle.getCharSequence(REMOTE_INPUT_KEY)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
}

@Composable
internal fun WearImReplyScreen(
    unreadIms: WearImUnreadSnapshot,
    listState: ScalingLazyListState,
    isSending: Boolean,
    feedbackBanner: @Composable () -> Unit,
    onSendReply: (WearCommand.SendImReply) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var selectedPeerId by rememberSaveable { mutableStateOf<String?>(null) }
    var dictateUnavailable by remember { mutableStateOf(false) }

    val threads = unreadIms.normalized().threads
    val selectedThread: WearImPreview? = selectedPeerId?.let { id ->
        threads.firstOrNull { it.peerId == id }
    }

    val remoteInputLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { activityResult ->
        val thread = selectedThread ?: return@rememberLauncherForActivityResult
        val dictated = extractImReplyText(activityResult.data) ?: return@rememberLauncherForActivityResult
        onSendReply(
            WearCommand.SendImReply(
                peerId = thread.peerId,
                message = dictated,
                peerName = thread.peerName,
            ),
        )
    }

    val cannedReplies = listOf(
        stringResource(R.string.wear_im_quick_reply_omw),
        stringResource(R.string.wear_im_quick_reply_brb),
        stringResource(R.string.wear_im_quick_reply_thanks),
        stringResource(R.string.wear_im_quick_reply_busy),
    )

    ScalingLazyColumn(
        modifier = modifier
            .fillMaxSize()
            .testTag(WearCompanionTestTags.IM_LIST),
        state = listState,
        autoCentering = AutoCenteringParams(itemIndex = 0),
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 24.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        item {
            ListHeader {
                Text(
                    text = selectedThread?.peerName ?: stringResource(R.string.wear_im_title),
                    color = WearStatusPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        item { feedbackBanner() }

        if (selectedThread != null) {
            item {
                TitleCard(
                    onClick = {},
                    enabled = false,
                    backgroundPainter = ColorPainter(WearStatusPalette.CardSurface),
                    contentColor = WearStatusPalette.TextSecondary,
                    titleColor = WearStatusPalette.TextPrimary,
                    title = {
                        Text(
                            text = selectedThread.peerName,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = selectedThread.lastMessagePreview,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            item {
                val prompt = stringResource(R.string.wear_im_reply_prompt, selectedThread.peerName)
                Chip(
                    onClick = {
                        dictateUnavailable = false
                        val launched = runCatching {
                            remoteInputLauncher.launch(buildImReplyRemoteInputIntent(prompt))
                        }.isSuccess
                        if (!launched) {
                            dictateUnavailable = true
                        }
                    },
                    enabled = !isSending,
                    colors = ChipDefaults.primaryChipColors(),
                    label = {
                        Text(
                            text = stringResource(R.string.wear_im_reply_dictate),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(WearCompanionTestTags.IM_DICTATE_CHIP),
                )
            }

            if (dictateUnavailable) {
                item {
                    Text(
                        text = stringResource(R.string.wear_im_dictate_unavailable),
                        color = WearStatusPalette.Error,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            items(cannedReplies) { replyText ->
                Chip(
                    onClick = {
                        onSendReply(
                            WearCommand.SendImReply(
                                peerId = selectedThread.peerId,
                                message = replyText,
                                peerName = selectedThread.peerName,
                            ),
                        )
                    },
                    enabled = !isSending,
                    colors = ChipDefaults.secondaryChipColors(),
                    label = {
                        Text(
                            text = replyText,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("${WearCompanionTestTags.IM_CANNED_CHIP_PREFIX}$replyText"),
                )
            }

            item {
                CompactChip(
                    onClick = {
                        selectedPeerId = null
                        dictateUnavailable = false
                    },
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
        } else {
            if (threads.isEmpty()) {
                item {
                    Text(
                        text = stringResource(R.string.wear_im_empty),
                        color = WearStatusPalette.TextSecondary,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag(WearCompanionTestTags.IM_EMPTY_TEXT),
                    )
                }
            } else {
                items(threads, key = { it.peerId }) { thread ->
                    TitleCard(
                        onClick = { selectedPeerId = thread.peerId },
                        enabled = !isSending,
                        backgroundPainter = ColorPainter(WearStatusPalette.CardSurface),
                        contentColor = WearStatusPalette.TextSecondary,
                        titleColor = WearStatusPalette.TextPrimary,
                        timeColor = WearStatusPalette.Online,
                        title = {
                            Text(
                                text = thread.peerName,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        time = {
                            Text(
                                text = stringResource(R.string.wear_unread_im_count, thread.unreadCount),
                                maxLines = 1,
                            )
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("${WearCompanionTestTags.IM_THREAD_PREFIX}${thread.peerId}"),
                    ) {
                        Text(
                            text = thread.lastMessagePreview,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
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
}
