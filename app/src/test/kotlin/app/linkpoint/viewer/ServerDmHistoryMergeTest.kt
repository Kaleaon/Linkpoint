package app.linkpoint.viewer

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.Friend
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.ServerDmHistoryClient
import app.linkpoint.core.net.ServerDmMessage
import app.linkpoint.viewer.data.ChatHistoryHydrator
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.ui.buildImThreadSummaries
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ServerDmHistoryMergeTest {
    private val selfId = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val ariaId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
    private val kaelenId = UUID.fromString("99999999-8888-7777-6666-555555555555")

    private fun serverMsg(
        peerId: UUID,
        msgId: String,
        fromId: UUID,
        fromName: String,
        message: String,
        timestampMs: Long,
    ): ServerDmMessage {
        val convId = ServerDmHistoryClient.directConversationId(selfId, peerId)
        val key = ServerDmHistoryClient.parseTimeUuid(msgId)!!
        return ServerDmMessage(
            conversationId = convId,
            msgId = msgId,
            fromId = fromId,
            fromName = fromName,
            message = message,
            dialog = 0,
            createdAtIso = "2026-11-24T18:30:00Z",
            timestampMs = timestampMs,
            key = key,
        )
    }

    @Test
    fun `ChatHistoryHydrator merges local logs, server DMs, and live ReadOfflineMsgs with zero duplicates`() {
        val ariaSession = Messages.imSessionId(selfId, ariaId)
        val msgId1 = "10000000-0000-11f1-8000-000000000001"
        val msgId2 = "20000000-0000-11f1-8000-000000000002"
        val msgId3 = "30000000-0000-11f1-8000-000000000003"

        val localRecords = mapOf(
            ChatLogStore.CHANNEL_LOCAL to listOf(
                ChatLogRecord(1_000_000L, ChatLogStore.CHANNEL_LOCAL, "Local Chat", "Bystander", "Hi local", false),
            ),
            "im_$ariaSession" to listOf(
                // Local-only older message (before server retention)
                ChatLogRecord(1_000_100L, "im_$ariaSession", "IM · Aria Vance", "Aria Vance", "Old local message", false),
                // Overlaps with server msgId1 (with 15s clock skew)
                ChatLogRecord(2_015_000L, "im_$ariaSession", "IM · Aria Vance", "Me", "Sent on Android earlier", true),
            ),
        )

        val serverDms = mapOf(
            ariaId to listOf(
                // Overlaps with local record above
                serverMsg(ariaId, msgId1, selfId, "Me", "Sent on Android earlier", 2_000_000L),
                // Desktop-only message not in local ChatLogStore
                serverMsg(ariaId, msgId2, ariaId, "Aria Vance", "Replied from Firestorm desktop", 3_000_000L),
                // Overlaps with ReadOfflineMsgs live entry below
                serverMsg(ariaId, msgId3, ariaId, "Aria Vance", "Are you back online?", 4_000_000L),
            ),
        )

        val liveOfflineIm = ChatEntry(
            id = 1L,
            kind = ChatKind.IM,
            fromId = ariaId,
            fromName = "Aria Vance",
            text = "Are you back online?",
            sessionId = ariaSession,
            outgoing = false,
            timestampMs = 4_003_000L,
            peerName = "Aria Vance",
            isHistorical = false,
        )

        val hydrated = ChatHistoryHydrator.hydrate(
            recordsByChannel = localRecords,
            selfId = selfId,
            friends = listOf(Friend(ariaId, "Aria Vance", true, 0, 0)),
            serverDmByPeer = serverDms,
            liveEntries = listOf(liveOfflineIm),
        )

        // Expected historical entries: 1 local chat + 3 unique IMs (Old local, Sent on Android, Replied from desktop).
        // msgId3 is suppressed because it is already present in liveOfflineIm.
        assertEquals(4, hydrated.chatEntries.size)
        assertTrue(hydrated.chatEntries.all { it.isHistorical && it.id < 0L })

        val imEntries = hydrated.chatEntries.filter { it.kind == ChatKind.IM }
        assertEquals(
            listOf("Old local message", "Sent on Android earlier", "Replied from Firestorm desktop"),
            imEntries.map { it.text },
        )
        assertEquals(msgId1, imEntries[1].serverMessageId)
        assertEquals(msgId2, imEntries[2].serverMessageId)
    }

    @Test
    fun `ChatHistoryHydrator hydrates server DMs when local ChatLogStore records are empty`() {
        val msgId1 = "10000000-0000-11f1-8000-000000000001"
        val hydrated = ChatHistoryHydrator.hydrate(
            recordsByChannel = emptyMap(),
            selfId = selfId,
            knownNames = mapOf(kaelenId to "Kaelen Frost"),
            serverDmByPeer = mapOf(
                kaelenId to listOf(
                    serverMsg(kaelenId, msgId1, kaelenId, "Kaelen Frost", "Synced without local logs", 5_000_000L),
                ),
            ),
        )
        assertEquals(1, hydrated.chatEntries.size)
        val entry = hydrated.chatEntries.single()
        assertEquals(ChatKind.IM, entry.kind)
        assertEquals(kaelenId, entry.fromId)
        assertEquals("Kaelen Frost", entry.peerName)
        assertEquals("Synced without local logs", entry.text)
        assertEquals(msgId1, entry.serverMessageId)
        assertTrue(entry.isHistorical && entry.id < 0L)
    }

    @Test
    fun `dismissedImThreads stays hidden for older synced server messages and reopens on newer remote message`() {
        val msgIdOld = "10000000-0000-11f1-8000-000000000001"
        val msgIdNew = "20000000-0000-11f1-8000-000000000002"
        val dismissedAtMs = mapOf(ariaId to 3_000_000L)

        // Older synced message (2_000_000L <= 3_000_000L) must NOT reopen dismissed thread.
        val olderHydrated = ChatHistoryHydrator.hydrate(
            recordsByChannel = emptyMap(),
            selfId = selfId,
            serverDmByPeer = mapOf(
                ariaId to listOf(
                    serverMsg(ariaId, msgIdOld, ariaId, "Aria Vance", "Earlier desktop msg", 2_000_000L),
                ),
            ),
        )
        val hiddenSummaries = buildImThreadSummaries(
            ims = olderHydrated.chatEntries,
            offers = emptyList(),
            openPeerId = null,
            openPeerName = "",
            selfId = selfId,
            dismissedAtMs = dismissedAtMs,
        )
        assertTrue("Dismissed thread must stay hidden for older synced messages", hiddenSummaries.isEmpty())

        // Newer remote message (4_000_000L > 3_000_000L) MUST reopen dismissed thread.
        val newerHydrated = ChatHistoryHydrator.hydrate(
            recordsByChannel = emptyMap(),
            selfId = selfId,
            serverDmByPeer = mapOf(
                ariaId to listOf(
                    serverMsg(ariaId, msgIdOld, ariaId, "Aria Vance", "Earlier desktop msg", 2_000_000L),
                    serverMsg(ariaId, msgIdNew, ariaId, "Aria Vance", "New reply after dismissal", 4_000_000L),
                ),
            ),
        )
        val reopenedSummaries = buildImThreadSummaries(
            ims = newerHydrated.chatEntries,
            offers = emptyList(),
            openPeerId = null,
            openPeerName = "",
            selfId = selfId,
            dismissedAtMs = dismissedAtMs,
        )
        assertEquals(1, reopenedSummaries.size)
        assertEquals(ariaId, reopenedSummaries.single().peerId)
        assertEquals("New reply after dismissal", reopenedSummaries.single().preview)
    }
}
