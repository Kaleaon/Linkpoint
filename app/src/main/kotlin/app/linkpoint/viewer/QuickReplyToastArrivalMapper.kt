package app.linkpoint.viewer

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.GroupChatEntry
import java.util.UUID

/**
 * Localized fallback titles the host supplies from string resources, so
 * the mapper never hardcodes display language. These mirror the
 * background notification fallbacks for the same arrivals.
 */
data class QuickReplyToastFallbacks(
    val resident: String,
    val group: String,
    val conference: String,
    val member: String,
)

/**
 * One live arrival mapped for [QuickReplyToastController.offer]:
 * the policy [candidate], the toast [title] and [text], and the
 * [replyTargetId] a quick reply is sent to (the peer for a private IM,
 * the group for group chat, the session for a conference).
 * [sourceEntryId] lets the host dedupe re-emitted entry lists.
 * [replyPeerName] is the raw peer name for a private-IM reply's
 * history label; it is never rendered, so RLVa name hiding can gate
 * [title] without polluting the transcript with the fallback.
 */
data class QuickReplyToastArrival(
    val candidate: QuickReplyToastCandidate,
    val title: String,
    val text: String,
    val replyTargetId: UUID?,
    val sourceEntryId: Long,
    val replyPeerName: String? = null,
)

/**
 * Maps live chat entries to quick-reply toast arrivals, mirroring the
 * identity and title rules [BackgroundNotificationManager] already
 * uses for the same messages (`im:<uuid>`, `group:<uuid>`,
 * `conference:<uuid>` conversation keys), so the foreground toast and
 * the background notification agree on which conversation a message
 * belongs to and the host's open/muted/bubble key sets apply to both.
 *
 * Only arrivals a resident can actually answer become toasts: private
 * IMs, group chat, and conference chat. Local chat, system lines, and
 * object IMs (no resident to reply to) map to null, as do outgoing,
 * historical (history replay), and blank-text entries. Suppression
 * beyond that (Do Not Disturb, muted, already open, stale) stays with
 * [QuickReplyToastPolicy]; this mapper only shapes the arrival.
 *
 * Resident names follow the RLVa `@shownames` gate the caller sampled
 * as [canShowNames] (the same `rlvaEnabled && !rlva.canShowNames()`
 * decision nearby chat consumes): while names are hidden, a private
 * IM's title and the group/conference sender prefix collapse to the
 * localized fallback. Self is exempt. A group title is not a resident
 * name and stays; a conference title is a participant-name list, so it
 * collapses to the conference fallback too. Identity (conversation key, reply
 * target, raw reply peer name) is never rewritten, so lifting the
 * restriction restores names on the next arrival.
 */
object QuickReplyToastArrivalMapper {

    fun fromChatEntry(
        entry: ChatEntry,
        fallbacks: QuickReplyToastFallbacks,
        selfId: UUID?,
        canShowNames: Boolean,
        nowMs: Long,
    ): QuickReplyToastArrival? {
        if (entry.kind != ChatKind.IM) return null
        if (entry.outgoing || entry.isHistorical) return null
        val text = entry.text.trim()
        if (text.isEmpty()) return null
        val rawName = entry.fromName.trim()
            .ifBlank { entry.peerName?.trim().orEmpty() }
        val fromSelf = selfId != null && entry.fromId == selfId
        val title = when {
            rawName.isEmpty() -> fallbacks.resident
            canShowNames || fromSelf -> rawName
            else -> fallbacks.resident
        }
        val targetId = entry.fromId ?: entry.sessionId
        val conversationKey = targetId?.let { "im:$it" }
            ?: "im:name:${rawName.ifBlank { fallbacks.resident }.lowercase()}"
        return QuickReplyToastArrival(
            candidate = QuickReplyToastCandidate(
                kind = QuickReplyToastKind.PRIVATE_IM,
                conversationKey = conversationKey,
                senderId = entry.fromId?.toString(),
                messageTimestampMs = entry.timestampMs.takeIf { it > 0L } ?: nowMs,
                fromSelf = fromSelf,
            ),
            title = title,
            text = text,
            replyTargetId = entry.fromId,
            sourceEntryId = entry.id,
            replyPeerName = rawName.ifBlank { null },
        )
    }

    fun fromGroupChatEntry(
        entry: GroupChatEntry,
        groupName: String,
        fallbacks: QuickReplyToastFallbacks,
        selfId: UUID?,
        canShowNames: Boolean,
        nowMs: Long,
    ): QuickReplyToastArrival? {
        if (entry.outgoing || entry.isHistorical) return null
        val text = entry.text.trim()
        if (text.isEmpty()) return null
        val sender = displaySender(
            entry.fromName,
            entry.fromId,
            selfId,
            canShowNames,
            fallbacks.member,
        )
        return QuickReplyToastArrival(
            candidate = QuickReplyToastCandidate(
                kind = QuickReplyToastKind.GROUP_IM,
                conversationKey = "group:${entry.groupId}",
                senderId = entry.fromId?.toString(),
                messageTimestampMs = entry.timestampMs.takeIf { it > 0L } ?: nowMs,
                fromSelf = selfId != null && entry.fromId == selfId,
            ),
            title = groupName.trim().ifBlank { fallbacks.group },
            text = "$sender: $text",
            replyTargetId = entry.groupId,
            sourceEntryId = entry.id,
        )
    }

    fun fromConferenceChatEntry(
        entry: ConferenceChatEntry,
        conferenceTitle: String,
        fallbacks: QuickReplyToastFallbacks,
        selfId: UUID?,
        canShowNames: Boolean,
        nowMs: Long,
    ): QuickReplyToastArrival? {
        if (entry.outgoing) return null
        val text = entry.text.trim()
        if (text.isEmpty()) return null
        val sender = displaySender(
            entry.fromName,
            entry.fromId,
            selfId,
            canShowNames,
            fallbacks.resident,
        )
        return QuickReplyToastArrival(
            candidate = QuickReplyToastCandidate(
                kind = QuickReplyToastKind.CONFERENCE_IM,
                conversationKey = "conference:${entry.sessionId}",
                senderId = entry.fromId?.toString(),
                messageTimestampMs = entry.timestampMs.takeIf { it > 0L } ?: nowMs,
                fromSelf = selfId != null && entry.fromId == selfId,
            ),
            title = if (canShowNames) {
                conferenceTitle.trim().ifBlank { fallbacks.conference }
            } else {
                fallbacks.conference
            },
            text = "$sender: $text",
            replyTargetId = entry.sessionId,
            sourceEntryId = entry.id,
        )
    }

    private fun displaySender(
        name: String,
        senderId: UUID?,
        selfId: UUID?,
        canShowNames: Boolean,
        fallback: String,
    ): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return fallback
        if (senderId != null && senderId == selfId) return trimmed
        return if (canShowNames) trimmed else fallback
    }
}
