package app.linkpoint.viewer.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.ChatDraftStore
import app.linkpoint.viewer.QuickReplySendFailure
import app.linkpoint.viewer.QuickReplySendResult
import app.linkpoint.viewer.QuickReplyToastController
import app.linkpoint.viewer.QuickReplyToastItem
import app.linkpoint.viewer.QuickReplyToastKind
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.safeTopBarPadding
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private val QUICK_REPLY_COMPACT_STACK_THRESHOLD = 360.dp
private val SWIPE_DISMISS_THRESHOLD_DP = 96.dp
private const val SWIPE_DISMISS_VELOCITY_PX_PER_SEC = 800f
private const val SWIPE_VELOCITY_MIN_OFFSET_PX = 24f

/** A quick reply can only be sent when sending is available and the resident typed something real. */
internal fun canSendQuickReply(
    draft: String,
    sendAvailable: Boolean = true,
): Boolean = sendAvailable && draft.isNotBlank()

/**
 * The single polite announcement for a toast arrival: who, what they said,
 * and - when repeats folded into the same card - how many messages the
 * card now stands for. [moreMessagesLabel] is the localized count text,
 * supplied by the caller so this stays language-free.
 */
internal fun quickReplyAnnouncement(
    title: String,
    text: String,
    messageCount: Int,
    moreMessagesLabel: String?,
): String {
    val base = listOf(title.trim(), text.trim()).filter { it.isNotEmpty() }
        .joinToString(": ")
    return if (messageCount > 1 && !moreMessagesLabel.isNullOrBlank()) {
        "$base ($moreMessagesLabel)"
    } else {
        base
    }
}

internal fun quickReplyChannelIcon(kind: QuickReplyToastKind): ImageVector = when (kind) {
    QuickReplyToastKind.PRIVATE_IM -> Icons.Filled.Person
    QuickReplyToastKind.GROUP_IM -> Icons.Filled.Groups
    QuickReplyToastKind.CONFERENCE_IM -> Icons.Filled.Forum
}

@Composable
private fun quickReplyChannelBadgeLabel(kind: QuickReplyToastKind): String = when (kind) {
    QuickReplyToastKind.PRIVATE_IM -> stringResource(R.string.quick_reply_channel_private_im)
    QuickReplyToastKind.GROUP_IM -> stringResource(R.string.quick_reply_channel_group_im)
    QuickReplyToastKind.CONFERENCE_IM -> stringResource(R.string.quick_reply_channel_conference_im)
}

@Composable
private fun quickReplyChannelTint(kind: QuickReplyToastKind): Color {
    val cs = MaterialTheme.colorScheme
    return when (kind) {
        QuickReplyToastKind.PRIVATE_IM -> cs.primary
        QuickReplyToastKind.GROUP_IM -> cs.secondary
        QuickReplyToastKind.CONFERENCE_IM -> cs.tertiary
    }
}

@Composable
private fun quickReplyErrorText(failure: QuickReplySendFailure): String = when (failure) {
    QuickReplySendFailure.Offline -> stringResource(R.string.quick_reply_error_offline)
    QuickReplySendFailure.RlvaRestricted -> stringResource(R.string.quick_reply_error_rlva_sendim)
    QuickReplySendFailure.MissingTarget -> stringResource(R.string.quick_reply_error_missing_target)
    is QuickReplySendFailure.TransportError -> stringResource(R.string.quick_reply_error_transport)
}

/**
 * Renders the foreground quick-reply toasts owned by [controller] and
 * drives their expiry: whenever the visible list changes, a timer is
 * armed for the next unprotected expiry and prunes on time, so the host
 * needs no tick of its own. Toasts being answered (reply focus or a
 * typed draft) are expiry-paused by the controller and never pruned
 * from under the resident.
 *
 * Sending is the host's job: [onSend] returns a typed [QuickReplySendResult].
 * Only [QuickReplySendResult.Sent] clears the shared draft and dismisses the
 * toast; any [QuickReplySendFailure] keeps the card and its draft on screen
 * with a localized inline error. [sendUnavailableReason] surfaces offline or
 * RLVa `@sendim` locks before the resident taps Send while keeping Open and
 * Dismiss available.
 */
@Composable
fun QuickReplyToastHost(
    controller: QuickReplyToastController,
    onSend: (QuickReplyToastItem, String) -> QuickReplySendResult,
    onOpen: (QuickReplyToastItem) -> Unit,
    modifier: Modifier = Modifier,
    draftStore: ChatDraftStore? = null,
    sendUnavailableReason: (QuickReplyToastItem) -> QuickReplySendFailure? = { null },
    applyTopInsetPadding: Boolean = true,
) {
    val items by controller.items.collectAsState()
    if (draftStore != null) {
        val drafts by draftStore.drafts.collectAsState()
        LaunchedEffect(drafts) {
            controller.syncDrafts(drafts)
        }
    }
    LaunchedEffect(items) {
        val nextExpiry = controller.nextExpiryMs() ?: return@LaunchedEffect
        delay((nextExpiry - System.currentTimeMillis()).coerceAtLeast(0L))
        val _ = controller.pruneExpired(System.currentTimeMillis())
    }
    if (items.isEmpty()) return
    val densityTokens = LocalLinkpointLook.current.densityTokens
    Column(
        modifier = modifier
            .then(
                if (applyTopInsetPadding) {
                    Modifier.safeTopBarPadding()
                } else {
                    Modifier
                },
            )
            .widthIn(max = 460.dp)
            .fillMaxWidth()
            .then(
                if (applyTopInsetPadding) {
                    Modifier.padding(densityTokens.screenContentPadding)
                } else {
                    Modifier
                },
            ),
        verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
    ) {
        items.forEach { item ->
            key(item.coalesceKey) {
                val unavailableReason = sendUnavailableReason(item)
                QuickReplyToastCard(
                    item = item,
                    unavailableReason = unavailableReason,
                    onDraftChange = { controller.setDraft(item.coalesceKey, it) },
                    onFocusChange = { focused ->
                        controller.setReplyFocused(
                            item.coalesceKey,
                            focused,
                            System.currentTimeMillis(),
                        )
                    },
                    onSend = {
                        controller.setSendError(item.coalesceKey, null)
                        when (val result = onSend(item, item.draft.trim())) {
                            QuickReplySendResult.Sent -> {
                                controller.clearDraft(item.coalesceKey)
                                val _ = controller.dismiss(item.coalesceKey)
                            }

                            is QuickReplySendFailure -> {
                                controller.setSendError(item.coalesceKey, result)
                            }

                            QuickReplySendResult.EmptyMessage -> Unit
                        }
                    },
                    onOpen = { onOpen(item) },
                    onDismiss = {
                        val _ = controller.dismiss(item.coalesceKey)
                    },
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QuickReplyToastCard(
    item: QuickReplyToastItem,
    unavailableReason: QuickReplySendFailure?,
    onDraftChange: (String) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    onSend: () -> Unit,
    onOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val densityTokens = LocalLinkpointLook.current.densityTokens
    val moreMessagesLabel = if (item.messageCount > 1) {
        pluralStringResource(R.plurals.quick_reply_new_messages, item.messageCount, item.messageCount)
    } else {
        null
    }
    val announcement = quickReplyAnnouncement(
        title = item.title,
        text = item.latestText,
        messageCount = item.messageCount,
        moreMessagesLabel = moreMessagesLabel,
    )
    val effectiveError = unavailableReason ?: item.sendError
    val sendEnabled = canSendQuickReply(item.draft, sendAvailable = unavailableReason == null)
    val channelIcon = quickReplyChannelIcon(item.kind)
    val channelBadge = quickReplyChannelBadgeLabel(item.kind)
    val channelTint = quickReplyChannelTint(item.kind)

    val density = LocalDensity.current
    val dismissThresholdPx = with(density) { SWIPE_DISMISS_THRESHOLD_DP.toPx() }
    val dragOffset = remember(item.coalesceKey) { Animatable(0f) }
    val coroutineScope = rememberCoroutineScope()

    ThemedSurface(
        role = ThemedSurfaceRole.PANEL,
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                translationX = dragOffset.value
                val progress = (abs(dragOffset.value) / (dismissThresholdPx * 2f)).coerceIn(0f, 0.7f)
                alpha = 1f - progress
            }
            .testTag("quick_reply_toast_${item.conversationKey}"),
    ) {
        Column(
            modifier = Modifier.padding(
                start = densityTokens.cardPadding,
                end = densityTokens.listSpacing,
                top = densityTokens.listSpacing,
                bottom = densityTokens.cardPadding,
            ),
            verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing / 2),
        ) {
            // Scope horizontal swipe-to-dismiss to the header/preview region above the composer
            // so horizontal dragging inside ThemedTextField text selection never dismisses the card.
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .draggable(
                        orientation = Orientation.Horizontal,
                        state = rememberDraggableState { delta ->
                            coroutineScope.launch {
                                dragOffset.snapTo(dragOffset.value + delta)
                            }
                        },
                        onDragStopped = { velocity ->
                            val offset = dragOffset.value
                            val shouldDismiss = abs(offset) >= dismissThresholdPx ||
                                (
                                    abs(velocity) >= SWIPE_DISMISS_VELOCITY_PX_PER_SEC &&
                                        abs(offset) >= SWIPE_VELOCITY_MIN_OFFSET_PX
                                    )
                            if (shouldDismiss) {
                                onDismiss()
                            } else {
                                coroutineScope.launch {
                                    dragOffset.animateTo(0f, spring())
                                }
                            }
                        },
                    )
                    .testTag("quick_reply_swipe_area_${item.conversationKey}"),
                verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing / 2),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = channelIcon,
                        contentDescription = null,
                        tint = channelTint,
                        modifier = Modifier
                            .size(20.dp)
                            .testTag("quick_reply_channel_icon_${item.conversationKey}"),
                    )
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    ThemedSurface(
                        role = ThemedSurfaceRole.BADGE,
                        modifier = Modifier
                            .semantics(mergeDescendants = true) {}
                            .testTag("quick_reply_channel_badge_${item.conversationKey}"),
                    ) {
                        Text(
                            text = channelBadge,
                            style = MaterialTheme.typography.labelSmall,
                            color = channelTint,
                            maxLines = 1,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                        )
                    }
                    if (moreMessagesLabel != null) {
                        Text(
                            text = moreMessagesLabel,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = densityTokens.listSpacing / 2),
                        )
                    }
                    ThemedIconButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .defaultMinSize(
                                minWidth = densityTokens.minTouchTarget,
                                minHeight = densityTokens.minTouchTarget,
                            )
                            .testTag("quick_reply_dismiss_${item.conversationKey}"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = stringResource(R.string.quick_reply_dismiss),
                        )
                    }
                }
                Text(
                    text = item.latestText,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .padding(end = densityTokens.listSpacing)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = announcement
                        },
                )
                if (effectiveError != null) {
                    Text(
                        text = quickReplyErrorText(effectiveError),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier
                            .padding(end = densityTokens.listSpacing)
                            .semantics {
                                liveRegion = LiveRegionMode.Polite
                            }
                            .testTag("quick_reply_error_${item.conversationKey}"),
                    )
                }
            }
            BoxWithConstraints(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = densityTokens.listSpacing / 2, end = densityTokens.listSpacing),
            ) {
                val stackActions = maxWidth < QUICK_REPLY_COMPACT_STACK_THRESHOLD
                val field: @Composable (Modifier) -> Unit = { fieldModifier ->
                    ThemedTextField(
                        value = item.draft,
                        onValueChange = onDraftChange,
                        placeholder = { Text(stringResource(R.string.quick_reply_hint)) },
                        accessibilityLabel = stringResource(R.string.quick_reply_hint),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                        keyboardActions = KeyboardActions(
                            onSend = { if (sendEnabled) onSend() },
                        ),
                        modifier = fieldModifier
                            .onFocusChanged { onFocusChange(it.isFocused) }
                            .testTag("quick_reply_field_${item.conversationKey}"),
                    )
                }
                val openButton: @Composable () -> Unit = {
                    ThemedButton(
                        onClick = onOpen,
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier
                            .defaultMinSize(minHeight = densityTokens.minTouchTarget)
                            .testTag("quick_reply_open_${item.conversationKey}"),
                    ) {
                        Text(stringResource(R.string.quick_reply_open))
                    }
                }
                val sendButton: @Composable () -> Unit = {
                    ThemedButton(
                        onClick = onSend,
                        enabled = sendEnabled,
                        modifier = Modifier
                            .defaultMinSize(minHeight = densityTokens.minTouchTarget)
                            .testTag("quick_reply_send_${item.conversationKey}"),
                    ) {
                        Text(stringResource(R.string.quick_reply_send))
                    }
                }
                if (stackActions) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
                    ) {
                        field(Modifier.fillMaxWidth())
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(densityTokens.listSpacing, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
                        ) {
                            openButton()
                            sendButton()
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(densityTokens.listSpacing),
                    ) {
                        field(Modifier.weight(1f))
                        openButton()
                        sendButton()
                    }
                }
            }
        }
    }
}
