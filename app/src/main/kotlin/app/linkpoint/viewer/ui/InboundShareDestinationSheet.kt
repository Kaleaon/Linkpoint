package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.viewer.ConversationBubblePolicy
import app.linkpoint.viewer.PendingInboundTextShare
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.audioClickable
import java.util.Locale
import java.util.UUID

/** Pure JVM-testable conversation row displayed inside [InboundShareDestinationSheet]. */
internal sealed class ShareConversationDestination {
    abstract val id: UUID
    abstract val displayName: String
    abstract val sortTimestampMs: Long

    data class PrivateIm(
        override val id: UUID,
        override val displayName: String,
        override val sortTimestampMs: Long,
    ) : ShareConversationDestination()

    data class GroupChat(
        override val id: UUID,
        override val displayName: String,
        override val sortTimestampMs: Long,
    ) : ShareConversationDestination()
}

/**
 * Builds a bounded, recency-sorted list of recent Private IMs and active/joined Group Chats
 * for the inbound text share destination picker.
 */
internal fun buildInboundShareConversations(
    imThreads: List<ImThreadSummary>,
    imsBySession: Map<UUID, List<ChatEntry>>,
    selfId: UUID?,
    knownNames: Map<UUID, String>,
    friends: List<Friend>,
    mutedIds: Set<UUID>,
    groups: List<GroupInfo>,
    groupChat: Map<UUID, List<GroupChatEntry>>,
    activeGroupSessions: Set<UUID>,
    maxItems: Int = 8,
    locale: Locale = Locale.getDefault(),
): List<ShareConversationDestination> {
    val destinations = ArrayList<ShareConversationDestination>()

    for (thread in imThreads) {
        if (thread.peerId in mutedIds) continue
        val sessionKey = selfId?.let { app.linkpoint.core.net.Messages.imSessionId(it, thread.peerId) } ?: thread.peerId
        val threadEntries = imsBySession[sessionKey].orEmpty()
        val displayName = resolveImThreadTitle(
            threadEntries = threadEntries,
            otherId = thread.peerId,
            knownNames = knownNames,
            friends = friends,
        ).takeUnless { it == "—" } ?: thread.peerName
        if (displayName.isBlank()) continue
        destinations += ShareConversationDestination.PrivateIm(
            id = thread.peerId,
            displayName = displayName,
            sortTimestampMs = thread.lastTimestampMs,
        )
    }

    val groupById = LinkedHashMap<UUID, GroupInfo>()
    for (group in groups) {
        groupById[group.id] = group
    }
    val candidateGroupIds = LinkedHashSet<UUID>()
    candidateGroupIds.addAll(activeGroupSessions)
    candidateGroupIds.addAll(groupChat.keys)
    for (group in groups) {
        candidateGroupIds.add(group.id)
    }

    for (groupId in candidateGroupIds) {
        val entries = groupChat[groupId].orEmpty()
        val isActive = groupId in activeGroupSessions || entries.isNotEmpty()
        val groupName = groupById[groupId]?.name?.takeIf { it.isNotBlank() } ?: continue
        val lastTimestamp = entries.lastOrNull()?.timestampMs ?: if (isActive) 1L else 0L
        destinations += ShareConversationDestination.GroupChat(
            id = groupId,
            displayName = groupName,
            sortTimestampMs = lastTimestamp,
        )
    }

    return destinations
        .sortedWith(
            compareByDescending<ShareConversationDestination> { it.sortTimestampMs }
                .thenBy(LocaleFormatters.stringComparator(locale = locale)) { it.displayName }
                .thenBy { it.id },
        )
        .take(maxItems)
}

@Composable
internal fun InboundShareDestinationSheet(host: ViewerHost) {
    val pendingShare by host.pendingInboundTextShare.collectAsState()
    val share = pendingShare?.takeIf { it.directShareTarget == null } ?: return

    val chat by host.session.chat.collectAsState()
    val offers by host.session.offers.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val friends by host.session.friends.collectAsState()
    val mutedIds by host.session.mutedIds.collectAsState()
    val groups by host.session.groups.collectAsState()
    val groupChat by host.session.groupChat.collectAsState()
    val activeGroupSessions by host.session.activeGroupSessions.collectAsState()
    val selfId = host.session.selfId

    val activeLocaleTags = LocalConfiguration.current.locales.toLanguageTags()
    val defaultLocale = Locale.getDefault()
    val conversations = remember(
        chat,
        offers,
        knownNames,
        friends,
        mutedIds,
        groups,
        groupChat,
        activeGroupSessions,
        selfId,
        activeLocaleTags,
        defaultLocale,
    ) {
        val ims = chat.filter { it.kind == ChatKind.IM }
        val imsBySession = ims.mapNotNull { entry -> entry.sessionId?.let { it to entry } }
            .groupBy(keySelector = { it.first }, valueTransform = { it.second })
        val imThreads = buildImThreadSummaries(
            ims = ims,
            offers = offers,
            openPeerId = null,
            openPeerName = "",
            selfId = selfId,
        )
        buildInboundShareConversations(
            imThreads = imThreads,
            imsBySession = imsBySession,
            selfId = selfId,
            knownNames = knownNames,
            friends = friends,
            mutedIds = mutedIds,
            groups = groups,
            groupChat = groupChat,
            activeGroupSessions = activeGroupSessions,
            locale = defaultLocale,
        )
    }

    InboundShareDestinationSheetContent(
        share = share,
        conversations = conversations,
        onSelectLocalChat = host::routePendingShareToLocalChat,
        onSelectIm = { peerId, displayName -> host.routePendingShareToIm(peerId, displayName) },
        onSelectGroup = { groupId, groupName -> host.routePendingShareToGroup(groupId, groupName) },
        onSaveAsNotecard = host::routePendingShareToNotecard,
        onDismiss = host::dismissPendingInboundTextShare,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InboundShareDestinationSheetContent(
    share: PendingInboundTextShare,
    conversations: List<ShareConversationDestination>,
    onSelectLocalChat: () -> Unit,
    onSelectIm: (UUID, String) -> Unit,
    onSelectGroup: (UUID, String) -> Unit,
    onSaveAsNotecard: () -> Unit,
    onDismiss: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        title = stringResource(R.string.inbound_share_sheet_title),
        onClose = onDismiss,
        closeTestTag = "inbound_share_sheet_close",
        closeContentDescription = stringResource(R.string.inbound_share_sheet_close_cd),
        modifier = Modifier.testTag("inbound_share_destination_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Elevated quoted shared text preview card
            Surface(
                shape = look.cardShape,
                color = cs.surfaceContainer,
                border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.55f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("inbound_share_preview_card"),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = stringResource(R.string.inbound_share_preview_quoted, share.text),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val subtitleText = share.sourceAppLabel?.takeIf { it.isNotBlank() }?.let { appLabel ->
                        stringResource(R.string.inbound_share_from_app_label, appLabel)
                    } ?: share.subject?.takeIf { it.isNotBlank() }
                    if (subtitleText != null) {
                        Text(
                            text = subtitleText,
                            style = MaterialTheme.typography.labelMedium,
                            color = cs.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            // Destination rows
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                ShareDestinationRow(
                    title = stringResource(R.string.inbound_share_dest_local_chat),
                    subtitle = stringResource(R.string.inbound_share_dest_local_chat_subtitle),
                    badgeBackground = cs.primaryContainer.copy(alpha = 0.22f),
                    badgeBorder = cs.primary.copy(alpha = 0.4f),
                    badgeContent = {
                        Icon(
                            imageVector = Icons.Filled.ChatBubbleOutline,
                            contentDescription = null,
                            tint = cs.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    },
                    onClick = onSelectLocalChat,
                    modifier = Modifier.testTag("inbound_share_dest_local"),
                )

                if (conversations.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.inbound_share_recent_conversations),
                        style = MaterialTheme.typography.labelMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp, top = 8.dp, bottom = 2.dp),
                    )

                    conversations.forEach { dest ->
                        val isGroup = dest is ShareConversationDestination.GroupChat
                        val initials = ConversationBubblePolicy.initialsFor(dest.displayName)
                        val badgeBg = if (isGroup) {
                            cs.subtleContainerTint(ContainerTone.PRIMARY)
                        } else {
                            cs.subtleContainerTint(ContainerTone.SECONDARY)
                        }
                        val badgeBorder = if (isGroup) {
                            cs.primary.copy(alpha = 0.45f)
                        } else {
                            cs.secondary.copy(alpha = 0.45f)
                        }
                        val badgeTextColor = if (isGroup) cs.primary else cs.secondary
                        val subtitle = if (isGroup) {
                            stringResource(R.string.inbound_share_dest_group_chat)
                        } else {
                            stringResource(R.string.inbound_share_dest_private_im)
                        }
                        val tagPrefix = if (isGroup) "inbound_share_dest_group_" else "inbound_share_dest_im_"
                        ShareDestinationRow(
                            title = dest.displayName,
                            subtitle = subtitle,
                            badgeBackground = badgeBg,
                            badgeBorder = badgeBorder,
                            badgeContent = {
                                Text(
                                    text = initials,
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.SemiBold,
                                    color = badgeTextColor,
                                )
                            },
                            onClick = {
                                when (dest) {
                                    is ShareConversationDestination.PrivateIm -> onSelectIm(dest.id, dest.displayName)
                                    is ShareConversationDestination.GroupChat -> onSelectGroup(dest.id, dest.displayName)
                                }
                            },
                            modifier = Modifier.testTag("$tagPrefix${dest.id}"),
                        )
                    }
                }
            }

            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))

            // Pinned bottom Notecard action
            ThemedButton(
                onClick = onSaveAsNotecard,
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("inbound_share_dest_notecard"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Description,
                    contentDescription = null,
                    tint = cs.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.inbound_share_dest_notecard),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ShareDestinationRow(
    title: String,
    subtitle: String,
    badgeBackground: Color,
    badgeBorder: Color,
    badgeContent: @Composable () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val look = LocalLinkpointLook.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(look.cardShape)
            .audioClickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(look.badgeShape)
                .background(badgeBackground)
                .border(1.dp, badgeBorder, look.badgeShape),
            contentAlignment = Alignment.Center,
        ) {
            badgeContent()
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = cs.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
