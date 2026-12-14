package app.linkpoint.viewer.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.R
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import java.util.UUID

private val EXPLICIT_SLURL_REGEX = Regex(
    """(?:secondlife://|sl://|hop://|https?://(?:maps\.secondlife\.com|(?:www\.)?slurl\.com)/secondlife/)[^\s<>"'\]]+""",
    RegexOption.IGNORE_CASE,
)

private const val TRAILING_URL_PUNCTUATION = ".,;:!?)>}]\"'"

/**
 * Extracts explicit Second Life / OpenSim SLurls from chat text using [SlurlParser.parseUrl],
 * deduplicating repeated links within the same message.
 */
internal fun extractSlurlDestinations(text: String): List<SlurlDestination> {
    if (text.isBlank()) return emptyList()
    val seen = LinkedHashSet<String>()
    val results = mutableListOf<SlurlDestination>()
    for (match in EXPLICIT_SLURL_REGEX.findAll(text)) {
        val candidate = match.value.trimEnd { it in TRAILING_URL_PUNCTUATION }
        val parsed = SlurlParser.parseUrl(candidate) ?: continue
        val key = "${parsed.region.lowercase()}/${parsed.x}/${parsed.y}/${parsed.z}/${parsed.gridHost.orEmpty().lowercase()}"
        if (seen.add(key)) {
            results += parsed
        }
    }
    return results
}

/**
 * Returns pending [PendingOffer.Lure] entries from [offers] belonging to the IM peer identified
 * by [peerId] (or matching [peerName] when the lure did not carry a sender UUID).
 */
internal fun matchLuresForPeer(
    offers: List<PendingOffer>,
    peerId: UUID,
    peerName: String,
): List<PendingOffer.Lure> = offers.filterIsInstance<PendingOffer.Lure>().filter { lure ->
    val agentId = lure.fromAgentId?.takeUnless { it == Messages.NULL_UUID }
    when {
        agentId != null -> agentId == peerId
        peerName.isNotBlank() -> lure.fromName.equals(peerName, ignoreCase = true)
        else -> false
    }
}

internal data class ImThreadSummary(
    val peerId: UUID,
    val peerName: String,
    val preview: String,
    val lastTimestampMs: Long,
    val hasPendingLure: Boolean = false,
)

/**
 * Builds the ordered list of IM threads for the horizontal chip switcher and inbox list,
 * merging message transcripts, any currently open peer, and pending teleport lure senders.
 */
internal fun buildImThreadSummaries(
    ims: List<ChatEntry>,
    offers: List<PendingOffer>,
    openPeerId: UUID?,
    openPeerName: String,
    selfId: UUID?,
): List<ImThreadSummary> {
    val byPeer = LinkedHashMap<UUID, ImThreadSummary>()
    val grouped = ims.groupBy { it.sessionId }.values
        .mapNotNull { thread ->
            val last = thread.lastOrNull() ?: return@mapNotNull null
            val peerEntry = thread.lastOrNull { !it.outgoing && it.fromId != null && it.fromId != selfId }
                ?: thread.lastOrNull { it.fromId != null && it.fromId != selfId }
                ?: last
            val peerId = peerEntry.fromId?.takeUnless { it == Messages.NULL_UUID } ?: return@mapNotNull null
            val peerName = thread.lastOrNull { !it.outgoing }?.fromName?.takeIf { it.isNotBlank() }
                ?: thread.lastOrNull { !it.peerName.isNullOrBlank() }?.peerName
                ?: peerEntry.fromName.ifBlank { "Resident" }
            ImThreadSummary(
                peerId = peerId,
                peerName = peerName,
                preview = last.text,
                lastTimestampMs = last.timestampMs,
            )
        }
        .sortedByDescending { it.lastTimestampMs }

    for (item in grouped) {
        byPeer[item.peerId] = item
    }

    for (lure in offers.filterIsInstance<PendingOffer.Lure>()) {
        val lurePeer = lure.fromAgentId?.takeUnless { it == Messages.NULL_UUID } ?: continue
        val existing = byPeer[lurePeer]
        if (existing != null) {
            byPeer[lurePeer] = existing.copy(hasPendingLure = true)
        } else {
            byPeer[lurePeer] = ImThreadSummary(
                peerId = lurePeer,
                peerName = lure.fromName.ifBlank { "Resident" },
                preview = lure.text.ifBlank { "Teleport offer" },
                lastTimestampMs = Long.MAX_VALUE - 1L,
                hasPendingLure = true,
            )
        }
    }

    if (openPeerId != null && !byPeer.containsKey(openPeerId)) {
        byPeer[openPeerId] = ImThreadSummary(
            peerId = openPeerId,
            peerName = openPeerName.ifBlank { "Resident" },
            preview = "",
            lastTimestampMs = Long.MAX_VALUE,
        )
    }

    return byPeer.values.sortedByDescending { it.lastTimestampMs }
}

/**
 * Returns the 0-based index of the last historical entry in a chronologically ordered transcript
 * so the `Previous session` divider renders immediately after restored messages and before any
 * live session lines (or `null` when the transcript contains no historical entries).
 */
internal fun findHistoryDividerIndex(isHistoricalFlags: List<Boolean>): Int? {
    val lastHistorical = isHistoricalFlags.indexOfLast { it }
    return if (lastHistorical >= 0) lastHistorical else null
}

internal data class GroupRosterParticipant(
    val id: UUID,
    val name: String,
    val isOnline: Boolean,
    val isNearby: Boolean,
    val isFriend: Boolean,
    val isSavedContact: Boolean,
    val isBlocked: Boolean,
    val isSelf: Boolean,
    val messageCount: Int,
)

/**
 * Derives the active Group Participant Roster purely from current session state (active group
 * speakers enriched with friends, nearby radar avatars, saved contacts, and mute list).
 */
internal fun buildGroupRosterParticipants(
    lines: List<GroupChatEntry>,
    friends: List<Friend>,
    nearby: List<NearbyAvatar>,
    contacts: List<Contact>,
    mutedIds: Set<UUID>,
    selfId: UUID?,
): List<GroupRosterParticipant> {
    val friendById = friends.associateBy { it.id }
    val nearbyIds = nearby.mapTo(HashSet()) { it.id }
    val contactIds = contacts.mapTo(HashSet()) { it.id }
    val counts = LinkedHashMap<UUID, Int>()
    val names = LinkedHashMap<UUID, String>()

    for (entry in lines) {
        val speakerId = entry.fromId?.takeUnless { it == Messages.NULL_UUID } ?: continue
        counts[speakerId] = (counts[speakerId] ?: 0) + 1
        val trimmed = entry.fromName.trim()
        if (trimmed.isNotEmpty() && !names.containsKey(speakerId)) {
            names[speakerId] = trimmed
        }
    }

    return counts.map { (id, count) ->
        val friend = friendById[id]
        val isNearby = id in nearbyIds
        val resolvedName = names[id]
            ?: friend?.name?.takeIf { it.isNotBlank() }
            ?: nearby.firstOrNull { it.id == id }?.name?.takeIf { it.isNotBlank() }
            ?: "Resident"
        GroupRosterParticipant(
            id = id,
            name = resolvedName,
            isOnline = friend?.online == true || isNearby || id == selfId,
            isNearby = isNearby,
            isFriend = friend != null,
            isSavedContact = id.toString() in contactIds,
            isBlocked = id in mutedIds,
            isSelf = id == selfId,
            messageCount = count,
        )
    }.sortedWith(
        compareByDescending<GroupRosterParticipant> { it.isOnline }
            .thenByDescending { it.isNearby }
            .thenBy { it.name.lowercase() },
    )
}

internal data class ChatMessageActionTarget(
    val senderId: UUID?,
    val senderName: String,
    val bodyText: String,
    val isOutgoing: Boolean,
    val isObject: Boolean,
    val canBlock: Boolean,
    val isMuted: Boolean,
)

@Composable
internal fun LandmarkCard(
    destination: SlurlDestination,
    onTeleport: () -> Unit,
    onViewOnMap: () -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    var saved by remember(destination) { mutableStateOf(false) }

    ThemedCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat_landmark_card"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(cs.primaryContainer.copy(alpha = 0.35f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Place,
                        contentDescription = null,
                        tint = cs.primary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = destination.region,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "${destination.x}, ${destination.y}, ${destination.z}",
                        style = MaterialTheme.typography.bodySmall,
                        color = cs.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ThemedButton(
                    onClick = onTeleport,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("landmark_card_teleport"),
                ) {
                    Text(
                        text = stringResource(R.string.social_info_teleport),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedButton(
                    onClick = onViewOnMap,
                    variant = ThemedButtonVariant.OUTLINED,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("landmark_card_view_map"),
                ) {
                    Text(
                        text = stringResource(R.string.social_chat_landmark_view_map),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ThemedButton(
                    onClick = {
                        onSave()
                        saved = true
                    },
                    variant = ThemedButtonVariant.OUTLINED,
                    enabled = !saved,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                    modifier = Modifier
                        .weight(0.85f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("landmark_card_save"),
                ) {
                    Text(
                        text = stringResource(
                            if (saved) R.string.social_chat_landmark_saved else R.string.social_chat_landmark_save,
                        ),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun LureCard(
    lure: PendingOffer.Lure,
    onAccept: () -> Unit,
    onDecline: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val embeddedDest = remember(lure.text) { extractSlurlDestinations(lure.text).firstOrNull() }
    val subtitle = embeddedDest?.toDisplayLabel()
        ?: stringResource(R.string.social_chat_lure_from, lure.fromName.ifBlank { "Resident" })

    ThemedCard(
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat_lure_card_${lure.id}"),
        accentBarColor = cs.secondary,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(MaterialTheme.shapes.small)
                        .background(cs.secondary.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Explore,
                        contentDescription = null,
                        tint = cs.secondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.social_chat_teleport_offer),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = cs.secondary,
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
            if (lure.text.isNotBlank()) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = cs.surfaceContainerHigh.copy(alpha = 0.75f),
                    border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "\"${lure.text.trim()}\"",
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurface,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ThemedButton(
                    onClick = onAccept,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("lure_card_accept_${lure.id}"),
                ) {
                    Text(stringResource(R.string.social_chat_accept))
                }
                ThemedButton(
                    onClick = onDecline,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("lure_card_decline_${lure.id}"),
                ) {
                    Text(stringResource(R.string.social_chat_decline))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatMessageActionSheet(
    target: ChatMessageActionTarget,
    onDismiss: () -> Unit,
    onOpenProfile: (UUID, String) -> Unit,
    onCopyMessage: (String) -> Unit,
    onToggleBlock: (UUID, String, Boolean, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        title = target.senderName.ifBlank { "Resident" },
        subtitle = stringResource(R.string.social_chat_message_actions),
        onClose = onDismiss,
        modifier = modifier.testTag("chat_message_action_sheet"),
    ) {
        if (target.senderId != null) {
            ThemedButton(
                onClick = {
                    onOpenProfile(target.senderId, target.senderName.ifBlank { "Resident" })
                    onDismiss()
                },
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("chat_message_action_profile"),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Filled.Person, contentDescription = null, tint = cs.onSurfaceVariant)
                    Text(
                        text = stringResource(R.string.social_chat_open_profile),
                        style = MaterialTheme.typography.bodyLarge,
                        color = cs.onSurface,
                    )
                }
            }
        }
        ThemedButton(
            onClick = {
                onCopyMessage(target.bodyText)
                onDismiss()
            },
            variant = ThemedButtonVariant.TEXT,
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("chat_message_action_copy"),
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Filled.ContentCopy, contentDescription = null, tint = cs.onSurfaceVariant)
                Text(
                    text = stringResource(R.string.social_chat_copy_message),
                    style = MaterialTheme.typography.bodyLarge,
                    color = cs.onSurface,
                )
            }
        }
        if (target.canBlock && target.senderId != null) {
            val actionColor = if (target.isMuted) cs.primary else cs.error
            ThemedButton(
                onClick = {
                    onToggleBlock(target.senderId, target.senderName, target.isObject, target.isMuted)
                    onDismiss()
                },
                variant = ThemedButtonVariant.TEXT,
                colors = ButtonDefaults.textButtonColors(contentColor = actionColor),
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("chat_message_action_block"),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Filled.Block, contentDescription = null, tint = actionColor)
                    Text(
                        text = stringResource(
                            if (target.isMuted) R.string.social_chat_unblock_resident else R.string.social_chat_block_resident,
                        ),
                        style = MaterialTheme.typography.bodyLarge,
                        color = actionColor,
                    )
                }
            }
        }
    }
}

@Composable
internal fun GroupRosterPanel(
    groupName: String,
    participants: List<GroupRosterParticipant>,
    onClose: () -> Unit,
    onOpenProfile: (UUID, String) -> Unit,
    onToggleBlock: (UUID, String, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val okColor = LocalLinkpoint.current.ok
    ThemedToolPanel(
        title = stringResource(R.string.social_chat_group_roster),
        subtitle = "$groupName · ${participants.size} active",
        onClose = onClose,
        modifier = modifier
            .fillMaxWidth()
            .testTag("group_roster_sheet"),
    ) {
        if (participants.isEmpty()) {
            Text(
                text = stringResource(R.string.social_chat_group_roster_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = cs.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp),
            ) {
                items(participants, key = { it.id }) { p ->
                    val statusParts = buildList {
                        if (p.isSelf) {
                            add("You")
                        } else if (p.isNearby) {
                            add("Nearby")
                        } else if (p.isOnline) {
                            add("Online")
                        }
                        if (p.isFriend) add("Friend")
                        if (p.isSavedContact && !p.isFriend) add("Contact")
                        if (p.isBlocked) add("Blocked")
                    }
                    val subtitleText = statusParts.ifEmpty { listOf("Active in session") }.joinToString(" · ")
                    SafeListItem(
                        leadingContent = {
                            Box(
                                modifier = Modifier
                                    .size(10.dp)
                                    .clip(CircleShape)
                                    .background(if (p.isOnline) okColor else cs.outlineVariant),
                            )
                        },
                        headlineContent = {
                            Text(
                                text = p.name,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        supportingContent = {
                            Text(
                                text = subtitleText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        },
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { onOpenProfile(p.id, p.name) },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("group_roster_profile_${p.id}"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Person,
                                        contentDescription = "Open profile for ${p.name}",
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                if (!p.isSelf) {
                                    IconButton(
                                        onClick = { onToggleBlock(p.id, p.name, p.isBlocked) },
                                        modifier = Modifier
                                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                            .testTag("group_roster_block_${p.id}"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Block,
                                            contentDescription = if (p.isBlocked) "Unblock ${p.name}" else "Block ${p.name}",
                                            tint = if (p.isBlocked) cs.primary else cs.error,
                                            modifier = Modifier.size(18.dp),
                                        )
                                    }
                                }
                            }
                        },
                        modifier = Modifier.testTag("group_roster_row_${p.id}"),
                    )
                    HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
                }
            }
        }
    }
}
