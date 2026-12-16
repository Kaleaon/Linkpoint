package app.linkpoint.core

import app.linkpoint.core.model.GroupChatEntry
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
)
