package app.linkpoint.core

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ChatHistoryHydrationTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    @Test
    fun `hydrateChatHistory and hydrateGroupChatHistory prepend history without incrementing unread counts`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = ViewerSession(noHttp, scope)
            val selfId = UUID.fromString("11111111-1111-1111-1111-111111111111")
            val peerId = UUID.fromString("22222222-2222-2222-2222-222222222222")
            val imSessionId = Messages.imSessionId(selfId, peerId)
            val groupId = UUID.fromString("33333333-3333-3333-3333-333333333333")

            val historicalLocal = ChatEntry(
                id = -101L,
                kind = ChatKind.LOCAL,
                fromId = peerId,
                fromName = "Aria Vance",
                text = "Earlier local message",
                outgoing = false,
                timestampMs = 1_000L,
                isHistorical = true,
            )
            val historicalIm = ChatEntry(
                id = -102L,
                kind = ChatKind.IM,
                fromId = peerId,
                fromName = "Aria Vance",
                text = "Meet me at the sandbox skybox when you relog.",
                sessionId = imSessionId,
                outgoing = false,
                timestampMs = 2_000L,
                peerName = "Aria Vance",
                isHistorical = true,
            )
            val historicalGroup = GroupChatEntry(
                id = -201L,
                groupId = groupId,
                fromId = peerId,
                fromName = "Aria Vance",
                text = "Group history line",
                outgoing = false,
                timestampMs = 3_000L,
                isHistorical = true,
            )

            session.hydrateChatHistory(listOf(historicalLocal, historicalIm))
            session.hydrateGroupChatHistory(mapOf(groupId to listOf(historicalGroup)))

            assertEquals(listOf(-101L, -102L), session.chat.value.map { it.id })
            assertTrue(session.chat.value.all { it.isHistorical })
            assertEquals(listOf(-201L), session.groupChat.value[groupId]?.map { it.id })
            assertEquals(0, session.chatUnreadState.value.totalCount)
            assertEquals(0, session.unreadLocalChat.value)
            assertTrue(session.unreadImCounts.value.isEmpty())
            assertTrue(session.unreadGroupCounts.value.isEmpty())

            // Repeated hydration is idempotent and does not duplicate historical entries.
            session.hydrateChatHistory(listOf(historicalLocal, historicalIm))
            session.hydrateGroupChatHistory(mapOf(groupId to listOf(historicalGroup)))
            assertEquals(2, session.chat.value.size)
            assertEquals(1, session.groupChat.value[groupId]?.size)

            // Live system message appended after hydration stays after historical entries.
            session.appendSystemMessage("Live notice")
            assertEquals(3, session.chat.value.size)
            assertTrue(session.chat.value[0].isHistorical)
            assertTrue(session.chat.value[1].isHistorical)
            assertTrue(!session.chat.value[2].isHistorical)

            // clearHistoricalChat strips historical entries while preserving live entries.
            session.clearHistoricalChat()
            assertEquals(1, session.chat.value.size)
            assertEquals("Live notice", session.chat.value.single().text)
            assertTrue(session.groupChat.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `hydrateChatHistory ignores non-historical or non-negative entries`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = ViewerSession(noHttp, scope)
            session.hydrateChatHistory(
                listOf(
                    ChatEntry(
                        id = 42L,
                        kind = ChatKind.LOCAL,
                        fromId = null,
                        fromName = "BadId",
                        text = "Should be ignored because id is positive",
                        timestampMs = 1_000L,
                        isHistorical = true,
                    ),
                    ChatEntry(
                        id = -5L,
                        kind = ChatKind.LOCAL,
                        fromId = null,
                        fromName = "NotHistorical",
                        text = "Should be ignored because isHistorical is false",
                        timestampMs = 2_000L,
                        isHistorical = false,
                    ),
                ),
            )
            assertTrue(session.chat.value.isEmpty())
        } finally {
            scope.cancel()
        }
    }
}
