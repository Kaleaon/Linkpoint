package app.linkpoint.core

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ViewerSessionRetainedChatTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    @Test
    fun `clearRetainedChat clears live and historical chat, group chat, conference chat, and unread counts`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val session = ViewerSession(noHttp, scope)
            val peerId = UUID.fromString("22222222-2222-2222-2222-222222222222")
            val groupId = UUID.fromString("33333333-3333-3333-3333-333333333333")

            session.hydrateChatHistory(
                listOf(
                    ChatEntry(
                        id = -10L,
                        kind = ChatKind.LOCAL,
                        fromId = peerId,
                        fromName = "Aria Vance",
                        text = "Historical local line",
                        timestampMs = 1_000L,
                        isHistorical = true,
                    ),
                ),
            )
            session.hydrateGroupChatHistory(
                mapOf(
                    groupId to listOf(
                        GroupChatEntry(
                            id = -20L,
                            groupId = groupId,
                            fromId = peerId,
                            fromName = "Aria Vance",
                            text = "Historical group line",
                            timestampMs = 2_000L,
                            isHistorical = true,
                        ),
                    ),
                ),
            )
            session.appendSystemMessage("Live session disconnect message")

            assertEquals(2, session.chat.value.size)
            assertEquals(1, session.groupChat.value[groupId]?.size)

            // clearHistoricalChat keeps live messages intact.
            session.clearHistoricalChat()
            assertEquals(1, session.chat.value.size)
            assertEquals("Live session disconnect message", session.chat.value.single().text)

            // clearRetainedChat removes all remaining in-memory transcripts and resets unread counts.
            session.clearRetainedChat()
            assertTrue(session.chat.value.isEmpty())
            assertTrue(session.groupChat.value.isEmpty())
            assertTrue(session.conferenceChat.value.isEmpty())
            assertEquals(0, session.chatUnreadState.value.totalCount)
        } finally {
            scope.cancel()
        }
    }
}
