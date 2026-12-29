package app.linkpoint.core

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.ConferenceSession
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.tools.PresenceStatus
import java.util.UUID

/**
 * Pure-JVM session continuity snapshot captured during transient disconnects when auto-reconnect
 * is intended, and restored on reconnect only when both [agentId] and [gridKey] match.
 */
data class ReconnectSessionSnapshot(
    val agentId: UUID,
    val gridKey: String,
    val groupSessionOrder: List<UUID>,
    val groupChat: Map<UUID, List<GroupChatEntry>>,
    val groupChatReadCursorIds: Map<UUID, Long>,
    val unreadGroupCounts: Map<UUID, Int>,
    val presenceStatus: PresenceStatus,
    val imChat: List<ChatEntry> = emptyList(),
    val imReadCursorIds: Map<UUID, Long> = emptyMap(),
    val conferenceSessions: Map<UUID, ConferenceSession> = emptyMap(),
    val conferenceChat: Map<UUID, List<ConferenceChatEntry>> = emptyMap(),
    val conferenceReadCursorIds: Map<UUID, Long> = emptyMap(),
    val groupNotices: List<GroupNotice> = emptyList(),
    val unreadNoticeCount: Int = 0,
    val unreadGroupNoticeCounts: Map<UUID, Int> = emptyMap(),
)

/**
 * Notification baseline published by [ViewerSession] immediately before re-emitting restored
 * reconnect snapshot flows so background notification observers advance their high-water marks
 * and skip duplicate alerts for restored entries while still notifying on subsequent messages.
 */
data class ReconnectRestoreWatermark(
    val maxChatId: Long = -1L,
    val maxGroupChatIds: Map<UUID, Long> = emptyMap(),
    val maxConferenceChatIds: Map<UUID, Long> = emptyMap(),
    val restoredNoticeIds: Set<UUID> = emptySet(),
) {
    companion object {
        val EMPTY = ReconnectRestoreWatermark()

        fun fromSnapshot(snapshot: ReconnectSessionSnapshot): ReconnectRestoreWatermark {
            val maxChatId = snapshot.imChat
                .filterNot { it.isHistorical }
                .maxOfOrNull { it.id }
                ?: -1L
            val maxGroupChatIds = LinkedHashMap<UUID, Long>()
            for ((groupId, entries) in snapshot.groupChat) {
                val maxId = entries.filterNot { it.isHistorical }.maxOfOrNull { it.id }
                if (maxId != null) {
                    maxGroupChatIds[groupId] = maxId
                }
            }
            val maxConferenceChatIds = LinkedHashMap<UUID, Long>()
            for ((conferenceId, entries) in snapshot.conferenceChat) {
                val maxId = entries.maxOfOrNull { it.id }
                if (maxId != null) {
                    maxConferenceChatIds[conferenceId] = maxId
                }
            }
            val restoredNoticeIds = snapshot.groupNotices.mapTo(LinkedHashSet(snapshot.groupNotices.size)) { it.id }
            return ReconnectRestoreWatermark(
                maxChatId = maxChatId,
                maxGroupChatIds = maxGroupChatIds,
                maxConferenceChatIds = maxConferenceChatIds,
                restoredNoticeIds = restoredNoticeIds,
            )
        }
    }
}
