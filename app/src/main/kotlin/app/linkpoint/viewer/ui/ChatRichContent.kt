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
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.ChatBubbleOutline
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CommentsDisabled
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupSessionParticipant
import app.linkpoint.core.model.NearbyAvatar
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.net.Messages
import app.linkpoint.core.tools.Contact
import app.linkpoint.core.tools.SlurlDestination
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.ContainerTone
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.subtleContainerTint
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.OverflowMenuAction
import app.linkpoint.viewer.ui.components.SafeListItem
import app.linkpoint.viewer.ui.components.StatusBadgeTone
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedCard
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedInlineStatusBanner
import app.linkpoint.viewer.ui.components.ThemedOverflowActionMenu
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.delay
import java.util.Locale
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
 * merging message transcripts, any currently open peer, and pending teleport lure senders,
 * while filtering out session-dismissed threads whose latest message is at or before their
 * dismissal timestamp (unless they have a pending lure or are currently open).
 */
internal fun buildImThreadSummaries(
    ims: List<ChatEntry>,
    offers: List<PendingOffer>,
    openPeerId: UUID?,
    openPeerName: String,
    selfId: UUID?,
    dismissedAtMs: Map<UUID, Long> = emptyMap(),
): List<ImThreadSummary> {
    val byPeer = LinkedHashMap<UUID, ImThreadSummary>()
    val grouped = ims.groupBy { it.sessionId }.values
        .mapNotNull { thread ->
            val last = thread.maxByOrNull { it.timestampMs } ?: return@mapNotNull null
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

    return byPeer.values
        .filter { summary ->
            val dismissedAt = dismissedAtMs[summary.peerId] ?: return@filter true
            summary.peerId == openPeerId ||
                summary.hasPendingLure ||
                summary.lastTimestampMs > dismissedAt
        }
        .sortedByDescending { it.lastTimestampMs }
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

internal enum class GroupRosterFilter {
    ALL,
    MODERATORS,
    MUTED,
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
    val isModerator: Boolean = false,
    val isTextMuted: Boolean = false,
    val isVoiceMuted: Boolean = false,
    val isLiveSessionMember: Boolean = false,
)

/**
 * Derives the active Group Participant Roster by merging live simulator session participants
 * (`ChatterBoxSessionAgentListUpdates`) with recent group speakers, enriched with friends,
 * nearby radar avatars, saved contacts, resolved names, and personal mute list.
 */
internal fun buildGroupRosterParticipants(
    lines: List<GroupChatEntry>,
    friends: List<Friend>,
    nearby: List<NearbyAvatar>,
    contacts: List<Contact>,
    mutedIds: Set<UUID>,
    selfId: UUID?,
    liveParticipants: Map<UUID, GroupSessionParticipant> = emptyMap(),
    knownNames: Map<UUID, String> = emptyMap(),
    locale: Locale = Locale.getDefault(),
    context: android.content.Context? = null,
): List<GroupRosterParticipant> {
    val friendById = friends.associateBy { it.id }
    val nearbyById = nearby.associateBy { it.id }
    val contactIds = contacts.mapTo(HashSet()) { it.id }
    val counts = LinkedHashMap<UUID, Int>()
    val names = LinkedHashMap<UUID, String>()

    for (entry in lines) {
        val speakerId = entry.fromId?.takeUnless { it == Messages.NULL_UUID } ?: continue
        counts[speakerId] = (counts[speakerId] ?: 0) + 1
        val trimmed = entry.fromName.trim()
        if (trimmed.isNotEmpty() && trimmed != "—" && !names.containsKey(speakerId)) {
            names[speakerId] = trimmed
        }
    }

    val allIds = LinkedHashSet<UUID>(liveParticipants.size + counts.size)
    for (id in liveParticipants.keys) {
        if (id != Messages.NULL_UUID) {
            val _ = allIds.add(id)
        }
    }
    for (id in counts.keys) {
        val _ = allIds.add(id)
    }

    return allIds.map { id ->
        val live = liveParticipants[id]
        val isLive = live != null
        val friend = friendById[id]
        val nearbyAvatar = nearbyById[id]
        val isNearby = nearbyAvatar != null
        val resolvedName = live?.name?.takeIf { it.isNotBlank() && it != "—" }
            ?: names[id]
            ?: knownNames[id]?.takeIf { it.isNotBlank() && it != "—" }
            ?: friend?.name?.takeIf { it.isNotBlank() }
            ?: nearbyAvatar?.name?.takeIf { it.isNotBlank() }
            ?: context?.getString(app.linkpoint.viewer.R.string.social_people_resident_fallback)
            ?: "Resident"
        GroupRosterParticipant(
            id = id,
            name = resolvedName,
            isOnline = isLive || friend?.online == true || isNearby || id == selfId,
            isNearby = isNearby,
            isFriend = friend != null,
            isSavedContact = id.toString() in contactIds,
            isBlocked = id in mutedIds,
            isSelf = id == selfId,
            messageCount = counts[id] ?: 0,
            isModerator = live?.isModerator == true,
            isTextMuted = live?.isTextMuted == true,
            isVoiceMuted = live?.isVoiceMuted == true,
            isLiveSessionMember = isLive,
        )
    }.sortedWith(
        compareByDescending<GroupRosterParticipant> { it.isModerator }
            .thenByDescending { it.isOnline }
            .thenByDescending { it.isNearby }
            .thenBy(LocaleFormatters.stringComparator(locale = locale)) { it.name }
            .thenBy { it.id },
    )
}

internal data class ChatMessageActionTarget(
    val messageId: Long = 0L,
    val senderId: UUID?,
    val senderName: String,
    val bodyText: String,
    val isOutgoing: Boolean,
    val isObject: Boolean,
    val canBlock: Boolean,
    val isMuted: Boolean,
    val canSendIm: Boolean = false,
    val canTranslate: Boolean = true,
    val isTranslated: Boolean = false,
    val showingOriginal: Boolean = false,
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
        contentPadding = PaddingValues(0.dp),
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
                        .background(cs.subtleContainerTint(ContainerTone.PRIMARY)),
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
        contentPadding = PaddingValues(0.dp),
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
    onSendIm: ((UUID, String) -> Unit)? = null,
    onTranslateMessage: ((ChatMessageActionTarget) -> Unit)? = null,
    onToggleOriginal: ((Long) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        title = target.senderName.ifBlank { stringResource(R.string.notif_fallback_resident) },
        subtitle = stringResource(R.string.social_chat_message_actions),
        onClose = onDismiss,
        scrollableBody = true,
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
        if (onSendIm != null && target.canSendIm && target.senderId != null) {
            ThemedButton(
                onClick = {
                    onSendIm(target.senderId, target.senderName.ifBlank { "Resident" })
                    onDismiss()
                },
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("chat_message_action_send_im"),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.AutoMirrored.Filled.Chat, contentDescription = null, tint = cs.onSurfaceVariant)
                    Text(
                        text = stringResource(R.string.social_chat_send_im),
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
        if (target.canTranslate && (onTranslateMessage != null || onToggleOriginal != null)) {
            val showingTranslated = target.isTranslated && !target.showingOriginal
            val actionLabel = when {
                showingTranslated -> stringResource(R.string.social_chat_show_original)
                target.isTranslated -> stringResource(R.string.social_chat_show_translation)
                else -> stringResource(R.string.social_chat_translate_action)
            }
            ThemedButton(
                onClick = {
                    if (target.isTranslated && onToggleOriginal != null) {
                        onToggleOriginal(target.messageId)
                    } else {
                        onTranslateMessage?.invoke(target)
                    }
                    onDismiss()
                },
                variant = ThemedButtonVariant.TEXT,
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag(
                        if (showingTranslated) {
                            "chat_message_action_show_original"
                        } else {
                            "chat_message_action_translate"
                        },
                    ),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Icon(Icons.Filled.Translate, contentDescription = null, tint = cs.primary)
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.bodyLarge,
                        color = cs.onSurface,
                    )
                }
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
    canModerate: Boolean = false,
    pendingMuteOverrides: Map<UUID, Pair<Boolean, Boolean>> = emptyMap(),
    moderationError: String? = null,
    onDismissError: (() -> Unit)? = null,
    onToggleGroupMute: ((UUID, Boolean, Boolean) -> Unit)? = null,
) {
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val okColor = lp.ok
    val warnColor = lp.warn
    var selectedFilter by remember { mutableStateOf(GroupRosterFilter.ALL) }

    val selectedStateDesc = stringResource(R.string.social_chat_group_roster_filter_selected)
    val notSelectedStateDesc = stringResource(R.string.social_chat_group_roster_filter_not_selected)
    val stateMutedLabel = stringResource(R.string.social_chat_group_roster_state_muted)
    val stateUnmutedLabel = stringResource(R.string.social_chat_group_roster_state_unmuted)
    val stateUpdatingLabel = stringResource(R.string.social_chat_group_roster_state_updating)
    val statusModerator = stringResource(R.string.social_chat_group_roster_status_moderator)
    val statusTextMuted = stringResource(R.string.social_chat_group_roster_status_text_muted)
    val statusVoiceMuted = stringResource(R.string.social_chat_group_roster_status_voice_muted)
    val statusYou = stringResource(R.string.social_chat_group_roster_status_you)
    val statusSilent = stringResource(R.string.social_chat_group_roster_status_silent)
    val statusNearby = stringResource(R.string.social_chat_group_roster_status_nearby)
    val statusOnline = stringResource(R.string.social_chat_group_roster_status_online)
    val statusFriend = stringResource(R.string.social_chat_group_roster_status_friend)
    val statusContact = stringResource(R.string.social_chat_group_roster_status_contact)
    val statusBlockedPersonally = stringResource(R.string.social_chat_group_roster_status_blocked_personally)
    val statusActive = stringResource(R.string.social_chat_group_roster_status_active)
    val openProfileLabel = stringResource(R.string.social_chat_open_profile)
    val blockPersonallyLabel = stringResource(R.string.social_chat_group_roster_block_personally)
    val unblockPersonallyLabel = stringResource(R.string.social_chat_group_roster_unblock_personally)

    val filteredParticipants = remember(participants, selectedFilter, pendingMuteOverrides) {
        when (selectedFilter) {
            GroupRosterFilter.ALL -> participants

            GroupRosterFilter.MODERATORS -> participants.filter { it.isModerator }

            GroupRosterFilter.MUTED -> participants.filter { p ->
                val pending = pendingMuteOverrides[p.id]
                val effectiveTextMuted = pending?.first ?: p.isTextMuted
                val effectiveVoiceMuted = pending?.second ?: p.isVoiceMuted
                effectiveTextMuted || effectiveVoiceMuted
            }
        }
    }

    ThemedToolPanel(
        title = stringResource(R.string.social_chat_group_roster),
        subtitle = pluralStringResource(R.plurals.social_chat_group_roster_subtitle, participants.size, groupName, participants.size),
        onClose = onClose,
        modifier = modifier
            .fillMaxWidth()
            .testTag("group_roster_sheet"),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedFlowActionRow(
                horizontalSpacing = 8.dp,
                verticalSpacing = 6.dp,
            ) {
                val allSelected = selectedFilter == GroupRosterFilter.ALL
                ThemedChip(
                    selected = allSelected,
                    onClick = { selectedFilter = GroupRosterFilter.ALL },
                    label = { Text(stringResource(R.string.social_chat_group_roster_filter_all)) },
                    modifier = Modifier
                        .semantics {
                            stateDescription = if (allSelected) selectedStateDesc else notSelectedStateDesc
                        }
                        .testTag("group_roster_filter_all"),
                )
                val moderatorsSelected = selectedFilter == GroupRosterFilter.MODERATORS
                ThemedChip(
                    selected = moderatorsSelected,
                    onClick = { selectedFilter = GroupRosterFilter.MODERATORS },
                    label = { Text(stringResource(R.string.social_chat_group_roster_filter_moderators)) },
                    modifier = Modifier
                        .semantics {
                            stateDescription = if (moderatorsSelected) selectedStateDesc else notSelectedStateDesc
                        }
                        .testTag("group_roster_filter_moderators"),
                )
                val mutedSelected = selectedFilter == GroupRosterFilter.MUTED
                ThemedChip(
                    selected = mutedSelected,
                    onClick = { selectedFilter = GroupRosterFilter.MUTED },
                    label = { Text(stringResource(R.string.social_chat_group_roster_filter_muted)) },
                    modifier = Modifier
                        .semantics {
                            stateDescription = if (mutedSelected) selectedStateDesc else notSelectedStateDesc
                        }
                        .testTag("group_roster_filter_muted"),
                )
            }

            if (!moderationError.isNullOrBlank()) {
                ThemedInlineStatusBanner(
                    message = moderationError,
                    tone = StatusBadgeTone.ERROR,
                    trailingAction = onDismissError?.let { dismiss ->
                        {
                            ThemedIconButton(
                                onClick = dismiss,
                                modifier = Modifier
                                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("group_roster_error_dismiss"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = stringResource(R.string.social_chat_group_roster_dismiss_error_cd),
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    },
                    modifier = Modifier.testTag("group_roster_error_banner"),
                )
            }

            if (filteredParticipants.isEmpty()) {
                val emptyText = when (selectedFilter) {
                    GroupRosterFilter.ALL -> stringResource(R.string.social_chat_group_roster_empty)
                    GroupRosterFilter.MODERATORS -> stringResource(R.string.social_chat_group_roster_empty_moderators)
                    GroupRosterFilter.MUTED -> stringResource(R.string.social_chat_group_roster_empty_muted)
                }
                Text(
                    text = emptyText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier
                        .padding(vertical = 8.dp)
                        .testTag("group_roster_empty_state"),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .testTag("group_roster_list"),
                ) {
                    items(filteredParticipants, key = { it.id }) { p ->
                        val pending = pendingMuteOverrides[p.id]
                        val isPending = pending != null
                        val effectiveTextMuted = pending?.first ?: p.isTextMuted
                        val effectiveVoiceMuted = pending?.second ?: p.isVoiceMuted

                        val statusParts = buildList {
                            if (p.isModerator) add(statusModerator)
                            if (effectiveTextMuted) add(statusTextMuted)
                            if (effectiveVoiceMuted) add(statusVoiceMuted)
                            if (p.isSelf) add(statusYou)
                            if (
                                p.isLiveSessionMember &&
                                p.messageCount == 0 &&
                                !p.isModerator &&
                                !effectiveTextMuted &&
                                !effectiveVoiceMuted &&
                                !p.isSelf
                            ) {
                                add(statusSilent)
                            }
                            if (p.isNearby) {
                                add(statusNearby)
                            } else if (p.isOnline) {
                                add(statusOnline)
                            }
                            if (p.isFriend) add(statusFriend)
                            if (p.isSavedContact && !p.isFriend) add(statusContact)
                            if (p.isBlocked) add(statusBlockedPersonally)
                        }
                        val subtitleText = statusParts.ifEmpty { listOf(statusActive) }.joinToString(" · ")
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
                                    if (p.isSelf) {
                                        ThemedIconButton(
                                            onClick = { onOpenProfile(p.id, p.name) },
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag("group_roster_profile_${p.id}"),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Person,
                                                contentDescription = stringResource(
                                                    R.string.social_chat_group_roster_open_profile_cd,
                                                    p.name,
                                                ),
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    } else if (canModerate && onToggleGroupMute != null) {
                                        val textMuteCd = stringResource(
                                            if (effectiveTextMuted) {
                                                R.string.social_chat_group_roster_unmute_text_cd
                                            } else {
                                                R.string.social_chat_group_roster_mute_text_cd
                                            },
                                            p.name,
                                        )
                                        val textMuteState = when {
                                            isPending -> stateUpdatingLabel
                                            effectiveTextMuted -> stateMutedLabel
                                            else -> stateUnmutedLabel
                                        }
                                        ThemedIconButton(
                                            onClick = {
                                                onToggleGroupMute(p.id, !effectiveTextMuted, effectiveVoiceMuted)
                                            },
                                            enabled = !isPending,
                                            colors = if (effectiveTextMuted) {
                                                IconButtonDefaults.iconButtonColors(
                                                    containerColor = warnColor.copy(alpha = 0.16f),
                                                    contentColor = warnColor,
                                                )
                                            } else {
                                                IconButtonDefaults.iconButtonColors(
                                                    contentColor = cs.onSurfaceVariant,
                                                )
                                            },
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .semantics { stateDescription = textMuteState }
                                                .testTag("group_roster_mute_text_${p.id}"),
                                        ) {
                                            Icon(
                                                imageVector = if (effectiveTextMuted) {
                                                    Icons.Filled.CommentsDisabled
                                                } else {
                                                    Icons.Filled.ChatBubbleOutline
                                                },
                                                contentDescription = textMuteCd,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }

                                        val voiceMuteCd = stringResource(
                                            if (effectiveVoiceMuted) {
                                                R.string.social_chat_group_roster_unmute_voice_cd
                                            } else {
                                                R.string.social_chat_group_roster_mute_voice_cd
                                            },
                                            p.name,
                                        )
                                        val voiceMuteState = when {
                                            isPending -> stateUpdatingLabel
                                            effectiveVoiceMuted -> stateMutedLabel
                                            else -> stateUnmutedLabel
                                        }
                                        ThemedIconButton(
                                            onClick = {
                                                onToggleGroupMute(p.id, effectiveTextMuted, !effectiveVoiceMuted)
                                            },
                                            enabled = !isPending,
                                            colors = if (effectiveVoiceMuted) {
                                                IconButtonDefaults.iconButtonColors(
                                                    containerColor = warnColor.copy(alpha = 0.16f),
                                                    contentColor = warnColor,
                                                )
                                            } else {
                                                IconButtonDefaults.iconButtonColors(
                                                    contentColor = cs.onSurfaceVariant,
                                                )
                                            },
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .semantics { stateDescription = voiceMuteState }
                                                .testTag("group_roster_mute_voice_${p.id}"),
                                        ) {
                                            Icon(
                                                imageVector = if (effectiveVoiceMuted) {
                                                    Icons.Filled.MicOff
                                                } else {
                                                    Icons.Filled.Mic
                                                },
                                                contentDescription = voiceMuteCd,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }

                                        ThemedOverflowActionMenu(
                                            actions = listOf(
                                                OverflowMenuAction(
                                                    label = openProfileLabel,
                                                    icon = Icons.Filled.Person,
                                                    testTag = "group_roster_profile_${p.id}",
                                                    onClick = { onOpenProfile(p.id, p.name) },
                                                ),
                                                OverflowMenuAction(
                                                    label = if (p.isBlocked) unblockPersonallyLabel else blockPersonallyLabel,
                                                    icon = Icons.Filled.Block,
                                                    destructive = !p.isBlocked,
                                                    testTag = "group_roster_block_${p.id}",
                                                    onClick = { onToggleBlock(p.id, p.name, p.isBlocked) },
                                                ),
                                            ),
                                            contentDescription = stringResource(
                                                R.string.social_chat_group_roster_more_options_cd,
                                                p.name,
                                            ),
                                            iconTint = cs.onSurfaceVariant,
                                            triggerTestTag = "group_roster_more_${p.id}",
                                            menuTestTag = "group_roster_more_menu_${p.id}",
                                        )
                                    } else {
                                        ThemedIconButton(
                                            onClick = { onOpenProfile(p.id, p.name) },
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag("group_roster_profile_${p.id}"),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Person,
                                                contentDescription = stringResource(
                                                    R.string.social_chat_group_roster_open_profile_cd,
                                                    p.name,
                                                ),
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                        ThemedIconButton(
                                            onClick = { onToggleBlock(p.id, p.name, p.isBlocked) },
                                            modifier = Modifier
                                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag("group_roster_block_${p.id}"),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Block,
                                                contentDescription = stringResource(
                                                    if (p.isBlocked) {
                                                        R.string.social_chat_group_roster_unblock_personally_cd
                                                    } else {
                                                        R.string.social_chat_group_roster_block_personally_cd
                                                    },
                                                    p.name,
                                                ),
                                                tint = if (p.isBlocked) cs.primary else cs.error,
                                                modifier = Modifier.size(20.dp),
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
}

/**
 * Bottom sheet for starting a new 1-to-1 IM directly from the Messages tab.
 * Reuses [buildResidentSuggestions] and [parseFallbackUuid] to search friends, nearby avatars,
 * and grid directory people while excluding the resident's own avatar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ImComposeResidentSheet(
    host: ViewerHost,
    isConnected: Boolean,
    onDismiss: () -> Unit,
    onSelectResident: (peerId: UUID, peerName: String) -> Unit,
) {
    val friends by host.session.friends.collectAsState()
    val nearby by host.session.nearby.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val gridSearch by host.session.gridSearch.collectAsState()
    val selfId = host.session.selfId
    var searchQuery by remember { mutableStateOf("") }
    val trimmedQuery = searchQuery.trim()
    val fallbackUuid = remember(trimmedQuery, selfId) {
        parseFallbackUuid(trimmedQuery)?.takeIf { it != selfId }
    }

    LaunchedEffect(friends, nearby) {
        val unknownIds = buildList {
            friends.forEach { if (it.name.isNullOrBlank()) add(it.id) }
            nearby.forEach { if (it.name.isNullOrBlank()) add(it.id) }
        }
        if (unknownIds.isNotEmpty()) {
            host.session.requestAvatarNames(unknownIds)
        }
    }

    LaunchedEffect(fallbackUuid) {
        if (fallbackUuid != null && knownNames[fallbackUuid].isNullOrBlank()) {
            host.session.requestAvatarNames(listOf(fallbackUuid))
        }
    }

    LaunchedEffect(trimmedQuery, isConnected, fallbackUuid) {
        if (isConnected && trimmedQuery.length >= 2 && fallbackUuid == null) {
            delay(250)
            host.session.searchPeople(trimmedQuery)
        }
    }

    val directUuidSource = stringResource(R.string.chat_im_compose_uuid_source)
    val residentSourceLabels = residentSuggestionSourceLabels()
    val suggestions = remember(
        trimmedQuery,
        gridSearch.people,
        nearby,
        friends,
        knownNames,
        selfId,
        fallbackUuid,
        directUuidSource,
        residentSourceLabels,
    ) {
        val merged = buildResidentSuggestions(
            query = trimmedQuery,
            directoryPeople = gridSearch.people,
            nearbyAvatars = nearby,
            friends = friends,
            knownNames = knownNames,
            selfId = selfId,
            sourceLabels = residentSourceLabels,
        )
        if (fallbackUuid != null && merged.none { it.agentId == fallbackUuid }) {
            val resolvedName = resolveResidentDisplayName(knownNames[fallbackUuid], null)
            listOf(
                ResidentSuggestion(
                    agentId = fallbackUuid,
                    name = resolvedName,
                    source = directUuidSource,
                ),
            ) + merged
        } else {
            merged
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val cs = MaterialTheme.colorScheme
    ThemedBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        title = stringResource(R.string.chat_im_compose_title),
        subtitle = stringResource(R.string.chat_im_compose_subtitle),
        onClose = onDismiss,
        modifier = Modifier.testTag("im_compose_resident_sheet"),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = {
                    Text(stringResource(R.string.chat_im_compose_search_placeholder))
                },
                leadingIcon = {
                    Icon(Icons.Filled.Search, contentDescription = null)
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        ThemedIconButton(
                            onClick = { searchQuery = "" },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Clear,
                                contentDescription = stringResource(R.string.chat_im_compose_clear_search_cd),
                            )
                        }
                    }
                },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(host.worldInput)
                    .testTag("im_compose_search_input"),
            )

            if (suggestions.isEmpty()) {
                Text(
                    text = stringResource(
                        if (trimmedQuery.isEmpty()) {
                            R.string.chat_im_compose_empty_initial
                        } else {
                            R.string.chat_im_compose_empty
                        },
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 12.dp)
                        .testTag("im_compose_empty_state"),
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .testTag("im_compose_resident_list"),
                ) {
                    items(suggestions, key = { it.agentId }) { suggestion ->
                        ThemedClickableSurface(
                            onClick = {
                                onSelectResident(suggestion.agentId, suggestion.name)
                            },
                            color = Color.Transparent,
                            modifier = Modifier
                                .fillMaxWidth()
                                .defaultMinSize(minHeight = 48.dp)
                                .testTag("im_compose_resident_row_${suggestion.agentId}"),
                        ) {
                            SafeListItem(
                                containerColor = Color.Transparent,
                                leadingContent = {
                                    Icon(
                                        imageVector = Icons.Filled.Person,
                                        contentDescription = null,
                                        tint = cs.primary,
                                    )
                                },
                                headlineContent = {
                                    Text(
                                        text = suggestion.name,
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                                supportingContent = {
                                    Text(
                                        text = suggestion.source,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                        }
                        HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.6f))
                    }
                }
            }
        }
    }
}
