package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ConferenceSession
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.DisconnectNotice
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.chat.ChatIntelligenceController
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.OverflowMenuAction
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedHudChip
import app.linkpoint.viewer.ui.components.ThemedOverflowActionMenu
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.audioSelectable
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import java.util.UUID

internal enum class PostDisconnectChatTab {
    LOCAL,
    IM,
    GROUPS,
}

internal data class RetainedChannelThread(
    val key: String,
    val title: String,
    val lastTimestampMs: Long,
    val messages: List<TranscriptMessage>,
    val aiThreadKey: String = key,
)

internal object PostDisconnectChatLogic {
    fun buildLocalTranscript(chat: List<ChatEntry>): List<TranscriptMessage> = chat
        .asSequence()
        .filter { !it.isHistorical }
        .filter { it.kind == ChatKind.LOCAL || it.kind == ChatKind.OBJECT_IM || it.kind == ChatKind.SYSTEM }
        .sortedWith(compareBy<ChatEntry> { it.timestampMs }.thenBy { it.id })
        .map { it.toTranscriptMessage() }
        .toList()

    fun buildImThreads(
        chat: List<ChatEntry>,
        conferenceChat: Map<UUID, List<ConferenceChatEntry>>,
        conferenceSessions: Map<UUID, ConferenceSession>,
        selfId: UUID?,
    ): List<RetainedChannelThread> {
        val threads = mutableListOf<RetainedChannelThread>()

        val liveIms = chat.filter { !it.isHistorical && it.kind == ChatKind.IM }
        liveIms.groupBy { entry ->
            entry.sessionId
                ?: entry.fromId?.takeUnless { it == Messages.NULL_UUID || it == selfId }
                ?: Messages.NULL_UUID
        }.forEach { (threadId, entries) ->
            val sorted = entries.sortedWith(compareBy<ChatEntry> { it.timestampMs }.thenBy { it.id })
            val last = sorted.lastOrNull() ?: return@forEach
            val peerName = sorted.lastOrNull { !it.outgoing }?.fromName?.takeIf { it.isNotBlank() }
                ?: sorted.lastOrNull { !it.peerName.isNullOrBlank() }?.peerName
                ?: last.fromName.ifBlank { "—" }
            val peerId = sorted.lastOrNull { !it.outgoing }?.fromId?.takeUnless { it == Messages.NULL_UUID || it == selfId }
                ?: if (selfId != null && threadId != Messages.NULL_UUID && sorted.any { it.sessionId == threadId }) {
                    Messages.imSessionId(selfId, threadId)
                } else {
                    threadId
                }
            threads += RetainedChannelThread(
                key = "im_$threadId",
                title = peerName,
                lastTimestampMs = last.timestampMs,
                messages = sorted.map { it.toTranscriptMessage() },
                aiThreadKey = ChatIntelligenceController.imThreadKey(peerId.toString()),
            )
        }

        conferenceChat.forEach { (confId, entries) ->
            if (entries.isEmpty()) return@forEach
            val sorted = entries.sortedWith(compareBy<ConferenceChatEntry> { it.timestampMs }.thenBy { it.id })
            val last = sorted.lastOrNull() ?: return@forEach
            val title = conferenceSessions[confId]?.title?.takeIf { it.isNotBlank() } ?: "—"
            threads += RetainedChannelThread(
                key = "conf_$confId",
                title = title,
                lastTimestampMs = last.timestampMs,
                messages = sorted.map { it.toTranscriptMessage() },
            )
        }

        return threads.sortedByDescending { it.lastTimestampMs }
    }

    fun buildGroupThreads(
        groupChat: Map<UUID, List<GroupChatEntry>>,
        groups: List<GroupInfo>,
    ): List<RetainedChannelThread> {
        val groupNames = groups.associate { it.id to it.name }
        return groupChat.entries.mapNotNull { (groupId, entries) ->
            val live = entries
                .filterNot { it.isHistorical }
                .sortedWith(compareBy<GroupChatEntry> { it.timestampMs }.thenBy { it.id })
            val last = live.lastOrNull() ?: return@mapNotNull null
            val title = groupNames[groupId]?.takeIf { it.isNotBlank() } ?: "—"
            RetainedChannelThread(
                key = "group_$groupId",
                title = title,
                lastTimestampMs = last.timestampMs,
                messages = live.map { it.toTranscriptMessage() },
                aiThreadKey = ChatIntelligenceController.groupThreadKey(groupId.toString()),
            )
        }.sortedByDescending { it.lastTimestampMs }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PostDisconnectChatSheet(
    host: ViewerHost,
    notice: DisconnectNotice,
    reconnectLabel: String,
    canReconnect: Boolean,
    onDismiss: () -> Unit,
    onReconnect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val chat by host.session.chat.collectAsState()
    val groupChat by host.session.groupChat.collectAsState()
    val conferenceChat by host.session.conferenceChat.collectAsState()
    val conferenceSessions by host.session.conferenceSessions.collectAsState()
    val groups by host.session.groups.collectAsState()
    val selfId = host.session.selfId

    val localMessages = remember(chat) {
        PostDisconnectChatLogic.buildLocalTranscript(chat)
    }
    val imThreads = remember(chat, conferenceChat, conferenceSessions, selfId) {
        PostDisconnectChatLogic.buildImThreads(
            chat = chat,
            conferenceChat = conferenceChat,
            conferenceSessions = conferenceSessions,
            selfId = selfId,
        )
    }
    val groupThreads = remember(groupChat, groups) {
        PostDisconnectChatLogic.buildGroupThreads(
            groupChat = groupChat,
            groups = groups,
        )
    }

    var activeTab by rememberSaveable { mutableStateOf(PostDisconnectChatTab.LOCAL) }
    var selectedImThreadKey by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedGroupThreadKey by rememberSaveable { mutableStateOf<String?>(null) }
    var copiedAnnouncement by remember { mutableStateOf("") }
    var copiedConfirmation by remember { mutableStateOf(false) }

    LaunchedEffect(imThreads) {
        if (selectedImThreadKey == null || imThreads.none { it.key == selectedImThreadKey }) {
            selectedImThreadKey = imThreads.firstOrNull()?.key
        }
    }
    LaunchedEffect(groupThreads) {
        if (selectedGroupThreadKey == null || groupThreads.none { it.key == selectedGroupThreadKey }) {
            selectedGroupThreadKey = groupThreads.firstOrNull()?.key
        }
    }

    val copiedText = stringResource(R.string.login_disconnect_chat_copied)
    val clipboardLabel = stringResource(R.string.login_disconnect_chat_clipboard_label)

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.login_disconnect_chat_sheet_title),
        onClose = onDismiss,
        closeTestTag = "post_disconnect_chat_close",
        closeContentDescription = stringResource(R.string.login_disconnect_chat_sheet_close_cd),
        modifier = modifier.testTag("post_disconnect_chat_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.8f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (copiedAnnouncement.isNotBlank()) {
                Box(
                    modifier = Modifier
                        .size(1.dp)
                        .linkpointPoliteStatus(copiedAnnouncement),
                )
            }

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = cs.subtleContainerTint(ContainerTone.ERROR),
                contentColor = cs.error,
                border = BorderStroke(1.dp, cs.error.copy(alpha = 0.40f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("post_disconnect_chat_banner"),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        tint = cs.error,
                        modifier = Modifier
                            .padding(top = 1.dp)
                            .size(18.dp),
                    )
                    Text(
                        text = stringResource(
                            R.string.login_disconnect_chat_sheet_banner,
                            notice.typedReason.formatLocalized(notice.regionName),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.error,
                        modifier = Modifier
                            .weight(1f)
                            .linkpointAssertiveAlert(),
                    )
                }
            }

            Surface(
                shape = MaterialTheme.shapes.medium,
                color = cs.surfaceContainerLow,
                border = BorderStroke(1.dp, cs.outlineVariant),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(4.dp)
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    PostDisconnectTabButton(
                        label = stringResource(R.string.login_disconnect_chat_tab_local),
                        selected = activeTab == PostDisconnectChatTab.LOCAL,
                        onClick = { activeTab = PostDisconnectChatTab.LOCAL },
                        testTag = "post_disconnect_chat_tab_local",
                        modifier = Modifier.weight(1f),
                    )
                    PostDisconnectTabButton(
                        label = stringResource(R.string.login_disconnect_chat_tab_im),
                        selected = activeTab == PostDisconnectChatTab.IM,
                        onClick = { activeTab = PostDisconnectChatTab.IM },
                        testTag = "post_disconnect_chat_tab_im",
                        modifier = Modifier.weight(1f),
                    )
                    PostDisconnectTabButton(
                        label = stringResource(R.string.login_disconnect_chat_tab_groups),
                        selected = activeTab == PostDisconnectChatTab.GROUPS,
                        onClick = { activeTab = PostDisconnectChatTab.GROUPS },
                        testTag = "post_disconnect_chat_tab_groups",
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            when (activeTab) {
                PostDisconnectChatTab.LOCAL -> Unit

                PostDisconnectChatTab.IM -> if (imThreads.size > 1) {
                    val activeImIndex = imThreads.indexOfFirst { it.key == selectedImThreadKey }.takeIf { it >= 0 }
                    val partitionedIm = partitionImSwitcherIndices(
                        totalCount = imThreads.size,
                        activeIndex = activeImIndex,
                    )
                    ThemedFlowActionRow(
                        modifier = Modifier
                            .selectableGroup()
                            .testTag("post_disconnect_chat_im_threads"),
                        horizontalSpacing = 6.dp,
                    ) {
                        for (threadIndex in partitionedIm.inline) {
                            val thread = imThreads[threadIndex]
                            ThemedHudChip(
                                label = thread.title,
                                icon = Icons.Filled.Person,
                                selected = thread.key == selectedImThreadKey,
                                role = Role.Tab,
                                onClick = { selectedImThreadKey = thread.key },
                                modifier = Modifier.testTag("post_disconnect_chat_thread_${thread.key}"),
                            )
                        }
                        if (partitionedIm.overflow.isNotEmpty()) {
                            val overflowActions = partitionedIm.overflow.map { threadIndex ->
                                val thread = imThreads[threadIndex]
                                OverflowMenuAction(
                                    label = thread.title,
                                    icon = Icons.Filled.Person,
                                    testTag = "post_disconnect_chat_thread_overflow_${thread.key}",
                                    onClick = { selectedImThreadKey = thread.key },
                                )
                            }
                            ThemedOverflowActionMenu(
                                actions = overflowActions,
                                contentDescription = stringResource(
                                    R.string.login_disconnect_chat_im_threads_more_cd,
                                    overflowActions.size,
                                ),
                                triggerTestTag = "post_disconnect_chat_im_threads_overflow_button",
                                menuTestTag = "post_disconnect_chat_im_threads_overflow_menu",
                            )
                        }
                    }
                }

                PostDisconnectChatTab.GROUPS -> if (groupThreads.size > 1) {
                    val activeGroupIndex = groupThreads.indexOfFirst { it.key == selectedGroupThreadKey }.takeIf { it >= 0 }
                    val partitionedGroups = partitionImSwitcherIndices(
                        totalCount = groupThreads.size,
                        activeIndex = activeGroupIndex,
                    )
                    ThemedFlowActionRow(
                        modifier = Modifier
                            .selectableGroup()
                            .testTag("post_disconnect_chat_group_threads"),
                        horizontalSpacing = 6.dp,
                    ) {
                        for (threadIndex in partitionedGroups.inline) {
                            val thread = groupThreads[threadIndex]
                            ThemedHudChip(
                                label = thread.title,
                                icon = Icons.Filled.Groups,
                                selected = thread.key == selectedGroupThreadKey,
                                role = Role.Tab,
                                onClick = { selectedGroupThreadKey = thread.key },
                                modifier = Modifier.testTag("post_disconnect_chat_thread_${thread.key}"),
                            )
                        }
                        if (partitionedGroups.overflow.isNotEmpty()) {
                            val overflowActions = partitionedGroups.overflow.map { threadIndex ->
                                val thread = groupThreads[threadIndex]
                                OverflowMenuAction(
                                    label = thread.title,
                                    icon = Icons.Filled.Groups,
                                    testTag = "post_disconnect_chat_thread_overflow_${thread.key}",
                                    onClick = { selectedGroupThreadKey = thread.key },
                                )
                            }
                            ThemedOverflowActionMenu(
                                actions = overflowActions,
                                contentDescription = stringResource(
                                    R.string.login_disconnect_chat_group_threads_more_cd,
                                    overflowActions.size,
                                ),
                                triggerTestTag = "post_disconnect_chat_group_threads_overflow_button",
                                menuTestTag = "post_disconnect_chat_group_threads_overflow_menu",
                            )
                        }
                    }
                }
            }

            val activeThreadKey: String
            val activeThreadTitle: String
            val displayedMessages: List<TranscriptMessage>
            val emptyMessage: String
            val rowPrefix: String
            when (activeTab) {
                PostDisconnectChatTab.LOCAL -> {
                    activeThreadKey = ChatIntelligenceController.localThreadKey()
                    activeThreadTitle = stringResource(R.string.login_disconnect_chat_tab_local)
                    displayedMessages = localMessages
                    emptyMessage = stringResource(R.string.login_disconnect_chat_empty_local)
                    rowPrefix = "post_disconnect_local_msg_"
                }

                PostDisconnectChatTab.IM -> {
                    val activeThread = imThreads.firstOrNull { it.key == selectedImThreadKey }
                        ?: imThreads.firstOrNull()
                    activeThreadKey = activeThread?.aiThreadKey ?: "im"
                    activeThreadTitle = activeThread?.title ?: stringResource(R.string.login_disconnect_chat_tab_im)
                    displayedMessages = activeThread?.messages.orEmpty()
                    emptyMessage = stringResource(R.string.login_disconnect_chat_empty_im)
                    rowPrefix = "post_disconnect_im_msg_"
                }

                PostDisconnectChatTab.GROUPS -> {
                    val activeThread = groupThreads.firstOrNull { it.key == selectedGroupThreadKey }
                        ?: groupThreads.firstOrNull()
                    activeThreadKey = activeThread?.aiThreadKey ?: "group"
                    activeThreadTitle = activeThread?.title ?: stringResource(R.string.login_disconnect_chat_tab_groups)
                    displayedMessages = activeThread?.messages.orEmpty()
                    emptyMessage = stringResource(R.string.login_disconnect_chat_empty_groups)
                    rowPrefix = "post_disconnect_group_msg_"
                }
            }

            val digestEnabled by host.chatAiDigestEnabled.collectAsState()
            val optedOutThreads by host.chatAiOptOutThreadIds.collectAsState()
            val isThreadOptedOut = activeThreadKey in optedOutThreads
            val digestStates by host.chatIntelligenceController.digestStates.collectAsState()
            val retainedDigestMessages = remember(displayedMessages) {
                displayedMessages.map { msg ->
                    app.linkpoint.core.chat.ChatDigestMessage(
                        id = msg.id,
                        senderName = msg.senderHeader,
                        text = msg.bodyText,
                        timestampMs = msg.timestampMs,
                        isOutgoing = msg.outgoing,
                        isSystem = msg.isSystem,
                    )
                }
            }
            LaunchedEffect(activeThreadKey, retainedDigestMessages, digestEnabled, isThreadOptedOut) {
                if (digestEnabled && !isThreadOptedOut && retainedDigestMessages.size >= ChatIntelligenceController.DEFAULT_RETAINED_THREAD_MIN_MESSAGES) {
                    host.chatIntelligenceController.summarizeRetainedThread(
                        threadKey = activeThreadKey,
                        threadTitle = activeThreadTitle,
                        messages = retainedDigestMessages,
                    )
                }
            }
            val retainedDigestState = digestStates[activeThreadKey]
            if (digestEnabled && !isThreadOptedOut && retainedDigestState != null) {
                ChatCatchUpDigestCard(
                    state = retainedDigestState,
                    onToggleExpanded = { host.chatIntelligenceController.toggleDigestExpanded(activeThreadKey) },
                    onDismiss = { host.chatIntelligenceController.dismissDigest(activeThreadKey) },
                    onOpenSlurl = null,
                    testTagPrefix = "post_disconnect_digest_card",
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                TranscriptList(
                    messages = displayedMessages,
                    emptyMessage = emptyMessage,
                    clipboardLabel = clipboardLabel,
                    rowTestTagPrefix = rowPrefix,
                    readOnly = true,
                    onCopiedMessage = {
                        copiedConfirmation = true
                        copiedAnnouncement = copiedText
                    },
                    selfId = selfId,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            if (displayedMessages.isNotEmpty()) {
                Text(
                    text = if (copiedConfirmation) {
                        copiedText
                    } else {
                        stringResource(R.string.login_disconnect_chat_copy_hint)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (copiedConfirmation) cs.primary else cs.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("post_disconnect_chat_copy_hint"),
                )
            }

            HorizontalDivider(color = cs.outlineVariant)

            ThemedButton(
                onClick = {
                    onDismiss()
                    onReconnect()
                },
                enabled = canReconnect,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("post_disconnect_chat_reconnect"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(reconnectLabel)
            }
        }
    }
}

@Composable
private fun PostDisconnectTabButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    testTag: String,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val bgColor = if (selected) cs.primaryContainer.copy(alpha = 0.22f) else Color.Transparent
    val border = if (selected) BorderStroke(1.dp, cs.primary.copy(alpha = 0.45f)) else null
    val contentColor = if (selected) cs.primary else cs.onSurfaceVariant

    Surface(
        shape = MaterialTheme.shapes.small,
        color = bgColor,
        contentColor = contentColor,
        border = border,
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .clip(MaterialTheme.shapes.small)
            .audioSelectable(
                selected = selected,
                role = Role.Tab,
                sound = UiInteractionSound.TAB_SWITCH,
                onClick = onClick,
            )
            .testTag(testTag),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
