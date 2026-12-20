package app.linkpoint.viewer.data

import app.linkpoint.core.chat.ChatHistoryDeduplicator
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.Friend
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.ServerDmMessage
import java.util.UUID

/** Bounded historical transcripts ready to hydrate into [app.linkpoint.core.ViewerSession]. */
data class HydratedChatHistory(
    val chatEntries: List<ChatEntry>,
    val groupEntries: Map<UUID, List<GroupChatEntry>>,
)

/** Destination conversation resolved from a saved [ChatLogRecord] card tap. */
sealed class ChatLogNavigationTarget {
    data object Local : ChatLogNavigationTarget()
    data class Im(val peerId: UUID, val peerName: String) : ChatLogNavigationTarget()
    data class Group(val groupId: UUID, val groupName: String) : ChatLogNavigationTarget()
}

/**
 * Pure converter from persisted [ChatLogStore] tail records into historical [ChatEntry] and
 * [GroupChatEntry] items with deterministic negative IDs and XOR-recovered 1-to-1 IM peer IDs.
 */
object ChatHistoryHydrator {
    private const val IM_CHANNEL_PREFIX = "im_"
    private const val GROUP_CHANNEL_PREFIX = "group_"
    private const val IM_LABEL_PREFIX = "IM · "
    private const val GROUP_LABEL_PREFIX = "Group · "

    fun hydrate(
        recordsByChannel: Map<String, List<ChatLogRecord>>,
        selfId: UUID,
        knownNames: Map<UUID, String> = emptyMap(),
        friends: List<Friend> = emptyList(),
        serverDmByPeer: Map<UUID, List<ServerDmMessage>> = emptyMap(),
        liveEntries: List<ChatEntry> = emptyList(),
    ): HydratedChatHistory {
        val nonImChatEntries = ArrayList<ChatEntry>()
        val localImEntries = ArrayList<ChatEntry>()
        val groupEntries = LinkedHashMap<UUID, List<GroupChatEntry>>()
        val usedIds = HashSet<Long>()

        for ((channelKey, records) in recordsByChannel) {
            if (records.isEmpty()) continue
            when {
                channelKey == ChatLogStore.CHANNEL_LOCAL -> {
                    records.forEachIndexed { index, record ->
                        val id = nextDeterministicNegativeId(channelKey, index, record, usedIds)
                        nonImChatEntries.add(
                            ChatEntry(
                                id = id,
                                kind = ChatKind.LOCAL,
                                fromId = if (record.outgoing) selfId else null,
                                fromName = record.senderName.ifBlank { "Resident" },
                                text = record.message,
                                chatType = 1,
                                sessionId = null,
                                outgoing = record.outgoing,
                                timestampMs = record.timestampMs,
                                isHistorical = true,
                            ),
                        )
                    }
                }

                channelKey.startsWith(IM_CHANNEL_PREFIX) -> {
                    val sessionUuid = parseUuidOrNull(channelKey.removePrefix(IM_CHANNEL_PREFIX)) ?: continue
                    val peerId = Messages.imSessionId(selfId, sessionUuid)
                    if (peerId == Messages.NULL_UUID) continue
                    val resolvedPeerName = resolveImPeerName(
                        peerId = peerId,
                        records = records,
                        knownNames = knownNames,
                        friends = friends,
                    )
                    records.forEachIndexed { index, record ->
                        val id = nextDeterministicNegativeId(channelKey, index, record, usedIds)
                        localImEntries.add(
                            ChatEntry(
                                id = id,
                                kind = ChatKind.IM,
                                fromId = peerId,
                                fromName = record.senderName.ifBlank { resolvedPeerName ?: "Resident" },
                                text = record.message,
                                chatType = 1,
                                sessionId = sessionUuid,
                                outgoing = record.outgoing,
                                timestampMs = record.timestampMs,
                                peerName = resolvedPeerName,
                                isHistorical = true,
                            ),
                        )
                    }
                }

                channelKey.startsWith(GROUP_CHANNEL_PREFIX) -> {
                    val groupId = parseUuidOrNull(channelKey.removePrefix(GROUP_CHANNEL_PREFIX)) ?: continue
                    val mapped = ArrayList<GroupChatEntry>(records.size)
                    records.forEachIndexed { index, record ->
                        val id = nextDeterministicNegativeId(channelKey, index, record, usedIds)
                        mapped.add(
                            GroupChatEntry(
                                id = id,
                                groupId = groupId,
                                fromId = if (record.outgoing) selfId else null,
                                fromName = record.senderName.ifBlank { "Resident" },
                                text = record.message,
                                outgoing = record.outgoing,
                                timestampMs = record.timestampMs,
                                isHistorical = true,
                            ),
                        )
                    }
                    if (mapped.isNotEmpty()) {
                        groupEntries[groupId] = mapped
                    }
                }
            }
        }

        val serverImEntries = ArrayList<ChatEntry>()
        for ((peerId, serverMessages) in serverDmByPeer) {
            if (peerId == Messages.NULL_UUID || peerId == selfId || serverMessages.isEmpty()) continue
            val sessionUuid = Messages.imSessionId(selfId, peerId)
            if (sessionUuid == Messages.NULL_UUID) continue
            val resolvedPeerName = resolveServerPeerName(
                peerId = peerId,
                selfId = selfId,
                messages = serverMessages,
                knownNames = knownNames,
                friends = friends,
            )
            for (msg in serverMessages) {
                val outgoing = msg.fromId == selfId
                val id = nextServerDeterministicNegativeId(msg.msgId, usedIds)
                serverImEntries.add(
                    ChatEntry(
                        id = id,
                        kind = ChatKind.IM,
                        fromId = peerId,
                        fromName = msg.fromName.ifBlank { resolvedPeerName ?: "Resident" },
                        text = msg.message,
                        chatType = 1,
                        sessionId = sessionUuid,
                        outgoing = outgoing,
                        timestampMs = msg.timestampMs,
                        peerName = resolvedPeerName,
                        isHistorical = true,
                        serverMessageId = msg.msgId,
                    ),
                )
            }
        }

        // Merge server DMs (primary: authoritative UTC timestamps + serverMessageId) with local IMs.
        val mergedImEntries = ChatHistoryDeduplicator.mergeImSources(
            primary = serverImEntries,
            secondary = localImEntries,
        )
        val dedupedImEntries = ChatHistoryDeduplicator.filterHistoricalDuplicatesAgainstLive(
            historical = mergedImEntries,
            live = liveEntries,
        )

        val chatEntries = ArrayList<ChatEntry>(nonImChatEntries.size + dedupedImEntries.size)
        chatEntries.addAll(nonImChatEntries)
        chatEntries.addAll(dedupedImEntries)
        chatEntries.sortBy { it.timestampMs }
        return HydratedChatHistory(
            chatEntries = chatEntries,
            groupEntries = groupEntries,
        )
    }

    /**
     * Resolves a saved [ChatLogRecord] into the corresponding [ChatLogNavigationTarget] for
     * one-tap navigation from `ChatLogHistorySheet` into `ChatScreen`.
     */
    fun resolveNavigationTarget(
        record: ChatLogRecord,
        selfId: UUID?,
        knownNames: Map<UUID, String> = emptyMap(),
        friends: List<Friend> = emptyList(),
        groups: List<GroupInfo> = emptyList(),
    ): ChatLogNavigationTarget? {
        val key = record.channelKey
        return when {
            key == ChatLogStore.CHANNEL_LOCAL -> ChatLogNavigationTarget.Local

            key.startsWith(IM_CHANNEL_PREFIX) -> {
                val me = selfId ?: return null
                val sessionUuid = parseUuidOrNull(key.removePrefix(IM_CHANNEL_PREFIX)) ?: return null
                val peerId = Messages.imSessionId(me, sessionUuid)
                if (peerId == Messages.NULL_UUID) return null
                val peerName = resolveImPeerName(
                    peerId = peerId,
                    records = listOf(record),
                    knownNames = knownNames,
                    friends = friends,
                ) ?: "Resident"
                ChatLogNavigationTarget.Im(peerId = peerId, peerName = peerName)
            }

            key.startsWith(GROUP_CHANNEL_PREFIX) -> {
                val groupId = parseUuidOrNull(key.removePrefix(GROUP_CHANNEL_PREFIX)) ?: return null
                val groupName = groups.firstOrNull { it.id == groupId }?.name?.takeIf { it.isNotBlank() }
                    ?: parseChannelLabel(record.channelLabel, GROUP_LABEL_PREFIX, genericFallback = "Group")
                    ?: "—"
                ChatLogNavigationTarget.Group(groupId = groupId, groupName = groupName)
            }

            else -> null
        }
    }

    internal fun deterministicNegativeId(
        channelKey: String,
        index: Int,
        record: ChatLogRecord,
    ): Long {
        var hash = -3750763034362895579L // FNV-1a 64-bit offset basis
        fun mix(str: String) {
            for (ch in str) {
                hash = hash xor ch.code.toLong()
                hash *= 1099511628211L
            }
            hash = hash xor 0xFFL
            hash *= 1099511628211L
        }
        mix(channelKey)
        mix(index.toString())
        mix(record.timestampMs.toString())
        mix(record.senderName)
        mix(if (record.outgoing) "1" else "0")
        mix(record.message)
        val positive = (hash and Long.MAX_VALUE).let { if (it == 0L) 1L else it }
        return -positive
    }

    private fun nextDeterministicNegativeId(
        channelKey: String,
        index: Int,
        record: ChatLogRecord,
        usedIds: MutableSet<Long>,
    ): Long {
        var candidate = deterministicNegativeId(channelKey, index, record)
        while (!usedIds.add(candidate)) {
            candidate = if (candidate <= Long.MIN_VALUE + 1L) -1L else candidate - 1L
        }
        return candidate
    }

    private fun nextServerDeterministicNegativeId(
        msgId: String,
        usedIds: MutableSet<Long>,
    ): Long {
        var hash = -3750763034362895579L
        val key = "server_dm|$msgId"
        for (ch in key) {
            hash = hash xor ch.code.toLong()
            hash *= 1099511628211L
        }
        val positive = (hash and Long.MAX_VALUE).let { if (it == 0L) 1L else it }
        var candidate = -positive
        while (!usedIds.add(candidate)) {
            candidate = if (candidate <= Long.MIN_VALUE + 1L) -1L else candidate - 1L
        }
        return candidate
    }

    private fun resolveServerPeerName(
        peerId: UUID,
        selfId: UUID,
        messages: List<ServerDmMessage>,
        knownNames: Map<UUID, String>,
        friends: List<Friend>,
    ): String? {
        knownNames[peerId]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        friends.firstOrNull { it.id == peerId }?.name?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        messages.lastOrNull { it.fromId != selfId }?.fromName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return null
    }

    private fun resolveImPeerName(
        peerId: UUID,
        records: List<ChatLogRecord>,
        knownNames: Map<UUID, String>,
        friends: List<Friend>,
    ): String? {
        knownNames[peerId]?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        friends.firstOrNull { it.id == peerId }?.name?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        records.lastOrNull { !it.outgoing }?.senderName?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        for (i in records.lastIndex downTo 0) {
            parseChannelLabel(records[i].channelLabel, IM_LABEL_PREFIX, genericFallback = "IM")?.let { return it }
        }
        return null
    }

    private fun parseChannelLabel(
        channelLabel: String,
        prefix: String,
        genericFallback: String,
    ): String? {
        val trimmed = channelLabel.trim()
        if (trimmed.isEmpty()) return null
        val stripped = if (trimmed.startsWith(prefix)) trimmed.removePrefix(prefix).trim() else trimmed
        if (stripped.isEmpty() || stripped.equals(genericFallback, ignoreCase = true)) return null
        return stripped
    }

    private fun parseUuidOrNull(raw: String): UUID? = runCatching { UUID.fromString(raw.trim()) }.getOrNull()
}
