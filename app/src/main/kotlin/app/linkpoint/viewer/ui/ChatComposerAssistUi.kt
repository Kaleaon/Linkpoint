package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.linkpoint.core.chat.ChatMentionMatcher
import app.linkpoint.core.chat.MentionCandidate
import app.linkpoint.core.chat.MentionQuery
import app.linkpoint.viewer.ChatDraftKey
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSurface
import app.linkpoint.viewer.ui.components.ThemedSurfaceRole
import java.util.UUID
import kotlin.math.roundToInt

/**
 * Coordinates per-thread sent-message history recall (hardware Up/Down or Ctrl+Up/Down and touch
 * controls) alongside `@mention` resident autocomplete for a chat composer.
 */
internal class ChatComposerAssistController(
    val mentionSuggestions: List<MentionCandidate>,
    val activeMentionQuery: MentionQuery?,
    val hasHistory: Boolean,
    val isRecalling: Boolean,
    val canRecallPrevious: Boolean,
    val canRecallNext: Boolean,
    val onFieldValueChange: (TextFieldValue) -> Unit,
    val handlePreviewKeyEvent: (KeyEvent) -> Boolean,
    val onRecallPrevious: () -> Unit,
    val onRecallNext: () -> Unit,
    val onSelectMention: (MentionCandidate) -> Unit,
    val recordSent: (String) -> Unit,
)

@Composable
internal fun rememberChatComposerAssistController(
    host: ViewerHost,
    threadKey: ChatDraftKey,
    autoReplace: ChatAutoReplaceController,
): ChatComposerAssistController {
    val allHistory by host.chatSentHistory.history.collectAsState()
    val historyLines = allHistory[threadKey].orEmpty()

    val nearby by host.session.nearby.collectAsState()
    val knownNames by host.session.knownNames.collectAsState()
    val groupRosters by host.session.groupSessionRosters.collectAsState()
    val groupMembers by host.session.groupMembers.collectAsState()
    val conferenceSessions by host.session.conferenceSessions.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by host.session.rlvaRestrictions.collectAsState()
    val canShowNames = remember(rlvaEnabled, rlvaRestrictions) {
        !(rlvaEnabled && !host.session.rlva.canShowNames())
    }
    val selfId = host.session.selfId

    var recallIndex by remember(threadKey, historyLines) { mutableStateOf<Int?>(null) }
    var savedDraft by remember(threadKey, historyLines) { mutableStateOf<String?>(null) }
    var deferredMention by remember(threadKey) { mutableStateOf<MentionCandidate?>(null) }

    val fieldValue = autoReplace.fieldValue

    val rawCandidates = remember(
        threadKey,
        nearby,
        knownNames,
        groupRosters,
        groupMembers,
        conferenceSessions,
        selfId,
    ) {
        buildMentionCandidates(
            threadKey = threadKey,
            selfId = selfId,
            nearby = nearby,
            knownNames = knownNames,
            groupRosters = groupRosters,
            groupMembers = groupMembers,
            conferenceSessions = conferenceSessions,
        )
    }

    val visibleCandidates = remember(rawCandidates, canShowNames) {
        NearbyChatNamePolicy.mentionCandidates(rawCandidates, canShowNames = canShowNames)
    }

    val activeMentionQuery = remember(fieldValue.text, fieldValue.selection) {
        ChatMentionMatcher.extractMentionQuery(
            text = fieldValue.text,
            cursorPosition = fieldValue.selection.end,
            selectionStart = fieldValue.selection.start,
        )
    }

    val mentionSuggestions = remember(activeMentionQuery, visibleCandidates) {
        val query = activeMentionQuery ?: return@remember emptyList()
        ChatMentionMatcher.matchCandidates(
            query = query.query,
            candidates = visibleCandidates,
        )
    }

    val applyMentionNow: (TextFieldValue, MentionCandidate) -> Unit = { currentValue, candidate ->
        val query = ChatMentionMatcher.extractMentionQuery(
            text = currentValue.text,
            cursorPosition = currentValue.selection.end,
            selectionStart = currentValue.selection.start,
        )
        if (query != null) {
            val replacement = ChatMentionMatcher.applyMention(
                text = currentValue.text,
                query = query,
                candidate = candidate,
            )
            recallIndex = null
            savedDraft = null
            autoReplace.replaceFieldValue(
                TextFieldValue(
                    text = replacement.text,
                    selection = TextRange(replacement.cursorPosition),
                ),
            )
        }
    }

    val handleValueChange: (TextFieldValue) -> Unit = { incoming ->
        if (incoming.text != fieldValue.text) {
            recallIndex = null
            savedDraft = null
        }
        val queued = deferredMention
        if (queued != null && incoming.composition == null) {
            deferredMention = null
            val query = ChatMentionMatcher.extractMentionQuery(
                text = incoming.text,
                cursorPosition = incoming.selection.end,
                selectionStart = incoming.selection.start,
            )
            if (query != null) {
                val replacement = ChatMentionMatcher.applyMention(
                    text = incoming.text,
                    query = query,
                    candidate = queued,
                )
                autoReplace.replaceFieldValue(
                    TextFieldValue(
                        text = replacement.text,
                        selection = TextRange(replacement.cursorPosition),
                    ),
                )
            } else {
                autoReplace.onFieldValueChange(incoming)
            }
        } else {
            autoReplace.onFieldValueChange(incoming)
        }
    }

    val canRecallPrevious = historyLines.isNotEmpty() && (recallIndex == null || recallIndex!! > 0)
    val canRecallNext = recallIndex != null

    val onRecallPrevious: () -> Unit = {
        if (historyLines.isNotEmpty()) {
            val current = recallIndex
            val targetIndex = when {
                current == null -> {
                    savedDraft = fieldValue.text
                    historyLines.lastIndex
                }

                current > 0 -> current - 1

                else -> null
            }
            if (targetIndex != null) {
                recallIndex = targetIndex
                deferredMention = null
                val line = historyLines[targetIndex]
                autoReplace.replaceFieldValue(
                    TextFieldValue(
                        text = line,
                        selection = TextRange(line.length),
                    ),
                )
            }
        }
    }

    val onRecallNext: () -> Unit = {
        val current = recallIndex
        if (current != null) {
            deferredMention = null
            if (current < historyLines.lastIndex) {
                val nextIndex = current + 1
                recallIndex = nextIndex
                val line = historyLines[nextIndex]
                autoReplace.replaceFieldValue(
                    TextFieldValue(
                        text = line,
                        selection = TextRange(line.length),
                    ),
                )
            } else {
                val restored = savedDraft.orEmpty()
                recallIndex = null
                savedDraft = null
                autoReplace.replaceFieldValue(
                    TextFieldValue(
                        text = restored,
                        selection = TextRange(restored.length),
                    ),
                )
            }
        }
    }

    val onSelectMention: (MentionCandidate) -> Unit = { candidate ->
        // Never mutate composer text while an Android IME composing span is active.
        if (fieldValue.composition != null) {
            deferredMention = candidate
        } else {
            deferredMention = null
            applyMentionNow(fieldValue, candidate)
        }
    }

    val handlePreviewKeyEvent: (KeyEvent) -> Boolean = { keyEvent ->
        if (keyEvent.type != KeyEventType.KeyDown) {
            false
        } else if (!ChatMentionMatcher.shouldHandleHistoryKey(fieldValue.text, keyEvent.isCtrlPressed)) {
            false
        } else {
            when (keyEvent.key) {
                Key.DirectionUp -> {
                    if (canRecallPrevious) {
                        onRecallPrevious()
                        true
                    } else {
                        false
                    }
                }

                Key.DirectionDown -> {
                    if (canRecallNext) {
                        onRecallNext()
                        true
                    } else {
                        false
                    }
                }

                else -> false
            }
        }
    }

    val recordSent: (String) -> Unit = { sentText ->
        recallIndex = null
        savedDraft = null
        deferredMention = null
        host.chatSentHistory.record(threadKey, sentText)
    }

    return ChatComposerAssistController(
        mentionSuggestions = mentionSuggestions,
        activeMentionQuery = activeMentionQuery,
        hasHistory = historyLines.isNotEmpty(),
        isRecalling = recallIndex != null,
        canRecallPrevious = canRecallPrevious,
        canRecallNext = canRecallNext,
        onFieldValueChange = handleValueChange,
        handlePreviewKeyEvent = handlePreviewKeyEvent,
        onRecallPrevious = onRecallPrevious,
        onRecallNext = onRecallNext,
        onSelectMention = onSelectMention,
        recordSent = recordSent,
    )
}

private fun buildMentionCandidates(
    threadKey: ChatDraftKey,
    selfId: UUID?,
    nearby: List<app.linkpoint.core.model.NearbyAvatar>,
    knownNames: Map<UUID, String>,
    groupRosters: Map<UUID, Map<UUID, app.linkpoint.core.model.GroupSessionParticipant>>,
    groupMembers: Map<UUID, app.linkpoint.core.model.GroupMembersState>,
    conferenceSessions: Map<UUID, app.linkpoint.core.model.ConferenceSession>,
): List<MentionCandidate> {
    val result = ArrayList<MentionCandidate>()
    val nearbyDistanceById = HashMap<UUID, Double>(nearby.size)
    for (avatar in nearby) {
        if (avatar.id == selfId) continue
        val dist = avatar.distance?.takeIf { it.isFinite() && it >= 0.0 }
        if (dist != null) {
            nearbyDistanceById[avatar.id] = dist
        }
        val name = avatar.name?.takeIf { it.isNotBlank() } ?: knownNames[avatar.id]
        if (!name.isNullOrBlank()) {
            result.add(
                MentionCandidate(
                    id = avatar.id,
                    displayName = name,
                    distanceMeters = dist,
                ),
            )
        }
    }

    when (threadKey) {
        ChatDraftKey.Local -> Unit

        is ChatDraftKey.Im -> {
            if (threadKey.peerId != selfId) {
                val peerName = knownNames[threadKey.peerId]
                if (!peerName.isNullOrBlank()) {
                    result.add(
                        MentionCandidate(
                            id = threadKey.peerId,
                            displayName = peerName,
                            distanceMeters = nearbyDistanceById[threadKey.peerId],
                        ),
                    )
                }
            }
        }

        is ChatDraftKey.Group -> {
            val activeRoster = groupRosters[threadKey.groupId].orEmpty()
            for (participant in activeRoster.values) {
                if (participant.agentId == selfId) continue
                val resolved = participant.name.takeIf { it.isNotBlank() && it != "—" }
                    ?: knownNames[participant.agentId]
                if (!resolved.isNullOrBlank()) {
                    result.add(
                        MentionCandidate(
                            id = participant.agentId,
                            displayName = resolved,
                            distanceMeters = nearbyDistanceById[participant.agentId],
                        ),
                    )
                }
            }
            val rosterState = groupMembers[threadKey.groupId]
            if (rosterState != null) {
                for (member in rosterState.members) {
                    if (member.agentId == selfId) continue
                    val resolved = knownNames[member.agentId]
                    if (!resolved.isNullOrBlank()) {
                        result.add(
                            MentionCandidate(
                                id = member.agentId,
                                displayName = resolved,
                                distanceMeters = nearbyDistanceById[member.agentId],
                            ),
                        )
                    }
                }
            }
        }

        is ChatDraftKey.Conference -> {
            val conference = conferenceSessions[threadKey.sessionId]
            if (conference != null) {
                for (pid in conference.participantIds) {
                    if (pid == selfId) continue
                    val resolved = conference.participantNames[pid]?.takeIf { it.isNotBlank() && it != "—" }
                        ?: knownNames[pid]
                    if (!resolved.isNullOrBlank()) {
                        result.add(
                            MentionCandidate(
                                id = pid,
                                displayName = resolved,
                                distanceMeters = nearbyDistanceById[pid],
                            ),
                        )
                    }
                }
            }
        }
    }

    return result
}

/**
 * Compact suggestion and history-recall strip sitting above chat composers.
 *
 * Displays wrapping `@mention` chips with optional nearby distance badges and 48dp touch
 * targets, alongside Previous/Next sent-message recall controls when history is available.
 */
@Composable
internal fun ChatComposerAssistStrip(
    controller: ChatComposerAssistController,
    modifier: Modifier = Modifier,
) {
    val showMentions = controller.mentionSuggestions.isNotEmpty()
    val showHistory = controller.hasHistory
    if (!showMentions && !showHistory) return

    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    ThemedSurface(
        role = ThemedSurfaceRole.TILE,
        containerColor = cs.surfaceContainer,
        contentColor = cs.onSurface,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = modifier
            .fillMaxWidth()
            .testTag("chat_composer_assist_strip"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = density.listSpacing, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
        ) {
            if (showMentions) {
                ThemedFlowActionRow(
                    modifier = Modifier
                        .weight(1f)
                        .testTag("chat_mention_strip"),
                    horizontalSpacing = density.listSpacing,
                    verticalSpacing = density.listSpacing / 2,
                ) {
                    controller.mentionSuggestions.forEachIndexed { index, candidate ->
                        MentionSuggestionChip(
                            candidate = candidate,
                            highlighted = index == 0,
                            onClick = { controller.onSelectMention(candidate) },
                        )
                    }
                }
            } else {
                Text(
                    text = if (controller.isRecalling) {
                        stringResource(R.string.social_chat_history_recalling)
                    } else {
                        ""
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = density.listSpacing / 2),
                )
            }

            if (showHistory) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    ThemedIconButton(
                        onClick = controller.onRecallPrevious,
                        enabled = controller.canRecallPrevious,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("chat_history_recall_prev"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.KeyboardArrowUp,
                            contentDescription = stringResource(R.string.social_chat_history_prev_cd),
                            tint = if (controller.canRecallPrevious) {
                                cs.onSurface
                            } else {
                                cs.onSurfaceVariant.copy(alpha = 0.38f)
                            },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    ThemedIconButton(
                        onClick = controller.onRecallNext,
                        enabled = controller.canRecallNext,
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("chat_history_recall_next"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.KeyboardArrowDown,
                            contentDescription = stringResource(R.string.social_chat_history_next_cd),
                            tint = if (controller.canRecallNext) {
                                cs.onSurface
                            } else {
                                cs.onSurfaceVariant.copy(alpha = 0.38f)
                            },
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MentionSuggestionChip(
    candidate: MentionCandidate,
    highlighted: Boolean,
    onClick: () -> Unit,
) {
    val density = LocalLinkpointLook.current.densityTokens
    val roundedMeters = candidate.distanceMeters?.roundToInt()
    val chipDescription = if (roundedMeters != null) {
        stringResource(R.string.social_chat_mention_chip_distance_cd, candidate.displayName, roundedMeters)
    } else {
        stringResource(R.string.social_chat_mention_chip_cd, candidate.displayName)
    }

    ThemedChip(
        onClick = onClick,
        selected = highlighted,
        label = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(density.listSpacing / 2),
            ) {
                Text(
                    text = "@${candidate.displayName}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (roundedMeters != null) {
                    Text(
                        text = stringResource(R.string.social_chat_mention_distance_short, roundedMeters),
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                    )
                }
            }
        },
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .semantics(mergeDescendants = true) {
                contentDescription = chipDescription
            }
            .testTag("chat_mention_chip_${candidate.id}"),
    )
}
