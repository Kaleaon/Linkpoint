package app.linkpoint.viewer

import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.ConferenceChatEntry
import app.linkpoint.core.model.GroupChatEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class QuickReplyToastArrivalMapperTest {
    private val fallbacks = QuickReplyToastFallbacks(
        resident = "Resident",
        group = "Group",
        conference = "Conference",
        member = "Member",
    )
    private val selfId: UUID = UUID.fromString("99999999-9999-9999-9999-999999999999")
    private val peerId: UUID = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val groupId: UUID = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val sessionId: UUID = UUID.fromString("33333333-3333-3333-3333-333333333333")

    private fun chatEntry(
        kind: ChatKind = ChatKind.IM,
        fromId: UUID? = peerId,
        fromName: String = "Ada Resident",
        text: String = "hello there",
        sessionId: UUID? = null,
        outgoing: Boolean = false,
        timestampMs: Long = 100_000L,
        peerName: String? = null,
        isHistorical: Boolean = false,
    ) = ChatEntry(
        id = 7L,
        kind = kind,
        fromId = fromId,
        fromName = fromName,
        text = text,
        sessionId = sessionId,
        outgoing = outgoing,
        timestampMs = timestampMs,
        peerName = peerName,
        isHistorical = isHistorical,
    )

    @Test
    fun privateImMapsWithBackgroundConversationKey() {
        val arrival = QuickReplyToastArrivalMapper.fromChatEntry(
            chatEntry(),
            fallbacks,
            selfId,
            canShowNames = true,
            nowMs = 100_500L,
        )!!
        assertEquals(QuickReplyToastKind.PRIVATE_IM, arrival.candidate.kind)
        assertEquals("im:$peerId", arrival.candidate.conversationKey)
        assertEquals(peerId.toString(), arrival.candidate.senderId)
        assertEquals(100_000L, arrival.candidate.messageTimestampMs)
        assertFalse(arrival.candidate.fromSelf)
        assertEquals("Ada Resident", arrival.title)
        assertEquals("hello there", arrival.text)
        assertEquals(peerId, arrival.replyTargetId)
        assertEquals(7L, arrival.sourceEntryId)
    }

    @Test
    fun privateImFallsBackToSessionThenNameKeyAndPeerNameTitle() {
        val bySession = QuickReplyToastArrivalMapper.fromChatEntry(
            chatEntry(fromId = null, sessionId = sessionId),
            fallbacks,
            selfId,
            canShowNames = true,
            nowMs = 100_500L,
        )!!
        assertEquals("im:$sessionId", bySession.candidate.conversationKey)
        assertNull(bySession.replyTargetId)

        val byName = QuickReplyToastArrivalMapper.fromChatEntry(
            chatEntry(fromId = null, fromName = " ", peerName = "Grace Resident"),
            fallbacks,
            selfId,
            canShowNames = true,
            nowMs = 100_500L,
        )!!
        assertEquals("im:name:grace resident", byName.candidate.conversationKey)
        assertEquals("Grace Resident", byName.title)

        val anonymous = QuickReplyToastArrivalMapper.fromChatEntry(
            chatEntry(fromId = null, fromName = ""),
            fallbacks,
            selfId,
            canShowNames = true,
            nowMs = 100_500L,
        )!!
        assertEquals("Resident", anonymous.title)
    }

    @Test
    fun nonAnswerableChatEntriesMapToNull() {
        for (kind in listOf(ChatKind.LOCAL, ChatKind.OBJECT_IM, ChatKind.SYSTEM)) {
            assertNull(
                kind.name,
                QuickReplyToastArrivalMapper.fromChatEntry(
                    chatEntry(kind = kind),
                    fallbacks,
                    selfId,
                    canShowNames = true,
                    nowMs = 100_500L,
                ),
            )
        }
        assertNull(
            QuickReplyToastArrivalMapper.fromChatEntry(
                chatEntry(outgoing = true),
                fallbacks,
                selfId,
                canShowNames = true,
                nowMs = 100_500L,
            ),
        )
        assertNull(
            QuickReplyToastArrivalMapper.fromChatEntry(
                chatEntry(isHistorical = true),
                fallbacks,
                selfId,
                canShowNames = true,
                nowMs = 100_500L,
            ),
        )
        assertNull(
            QuickReplyToastArrivalMapper.fromChatEntry(
                chatEntry(text = "  "),
                fallbacks,
                selfId,
                canShowNames = true,
                nowMs = 100_500L,
            ),
        )
    }

    @Test
    fun selfSentAndZeroTimestampAreMarkedForThePolicy() {
        val arrival = QuickReplyToastArrivalMapper.fromChatEntry(
            chatEntry(fromId = selfId, timestampMs = 0L),
            fallbacks,
            selfId,
            canShowNames = true,
            nowMs = 100_500L,
        )!!
        assertTrue(arrival.candidate.fromSelf)
        assertEquals(100_500L, arrival.candidate.messageTimestampMs)
    }

    @Test
    fun groupChatMapsWithSenderPrefixedText() {
        val entry = GroupChatEntry(
            id = 11L,
            groupId = groupId,
            fromId = peerId,
            fromName = "Ada Resident",
            text = "meeting at noon",
            timestampMs = 100_000L,
        )
        val arrival = QuickReplyToastArrivalMapper.fromGroupChatEntry(
            entry,
            groupName = "Builders",
            fallbacks = fallbacks,
            selfId = selfId,
            canShowNames = true,
            nowMs = 100_500L,
        )!!
        assertEquals(QuickReplyToastKind.GROUP_IM, arrival.candidate.kind)
        assertEquals("group:$groupId", arrival.candidate.conversationKey)
        assertEquals("Builders", arrival.title)
        assertEquals("Ada Resident: meeting at noon", arrival.text)
        assertEquals(groupId, arrival.replyTargetId)
        assertEquals(11L, arrival.sourceEntryId)

        val anonymous = QuickReplyToastArrivalMapper.fromGroupChatEntry(
            entry.copy(fromName = "", outgoing = false),
            groupName = " ",
            fallbacks = fallbacks,
            selfId = selfId,
            canShowNames = true,
            nowMs = 100_500L,
        )!!
        assertEquals("Group", anonymous.title)
        assertEquals("Member: meeting at noon", anonymous.text)

        assertNull(
            QuickReplyToastArrivalMapper.fromGroupChatEntry(
                entry.copy(outgoing = true),
                groupName = "Builders",
                fallbacks = fallbacks,
                selfId = selfId,
                canShowNames = true,
                nowMs = 100_500L,
            ),
        )
        assertNull(
            QuickReplyToastArrivalMapper.fromGroupChatEntry(
                entry.copy(isHistorical = true),
                groupName = "Builders",
                fallbacks = fallbacks,
                selfId = selfId,
                canShowNames = true,
                nowMs = 100_500L,
            ),
        )
    }

    @Test
    fun conferenceChatMapsWithSessionKey() {
        val entry = ConferenceChatEntry(
            id = 13L,
            sessionId = sessionId,
            fromId = peerId,
            fromName = "Ada Resident",
            text = "can you hear me",
            timestampMs = 100_000L,
        )
        val arrival = QuickReplyToastArrivalMapper.fromConferenceChatEntry(
            entry,
            conferenceTitle = "Ada, Grace",
            fallbacks = fallbacks,
            selfId = selfId,
            canShowNames = true,
            nowMs = 100_500L,
        )!!
        assertEquals(QuickReplyToastKind.CONFERENCE_IM, arrival.candidate.kind)
        assertEquals("conference:$sessionId", arrival.candidate.conversationKey)
        assertEquals("Ada, Grace", arrival.title)
        assertEquals("Ada Resident: can you hear me", arrival.text)
        assertEquals(sessionId, arrival.replyTargetId)

        val anonymous = QuickReplyToastArrivalMapper.fromConferenceChatEntry(
            entry.copy(fromName = ""),
            conferenceTitle = "",
            fallbacks = fallbacks,
            selfId = selfId,
            canShowNames = true,
            nowMs = 100_500L,
        )!!
        assertEquals("Conference", anonymous.title)
        assertEquals("Resident: can you hear me", anonymous.text)

        assertNull(
            QuickReplyToastArrivalMapper.fromConferenceChatEntry(
                entry.copy(outgoing = true),
                conferenceTitle = "Ada, Grace",
                fallbacks = fallbacks,
                selfId = selfId,
                canShowNames = true,
                nowMs = 100_500L,
            ),
        )
        assertNull(
            QuickReplyToastArrivalMapper.fromConferenceChatEntry(
                entry.copy(text = ""),
                conferenceTitle = "Ada, Grace",
                fallbacks = fallbacks,
                selfId = selfId,
                canShowNames = true,
                nowMs = 100_500L,
            ),
        )
    }

    @Test
    fun hiddenNamesGateTitleAndSenderPrefixesButKeepIdentity() {
        val im = QuickReplyToastArrivalMapper.fromChatEntry(
            chatEntry(),
            fallbacks,
            selfId,
            canShowNames = false,
            nowMs = 100_500L,
        )!!
        assertEquals("Resident", im.title)
        assertEquals("Ada Resident", im.replyPeerName)
        assertEquals("im:$peerId", im.candidate.conversationKey)
        assertEquals(peerId, im.replyTargetId)

        val nameKeyed = QuickReplyToastArrivalMapper.fromChatEntry(
            chatEntry(fromId = null, fromName = "Grace Resident"),
            fallbacks,
            selfId,
            canShowNames = false,
            nowMs = 100_500L,
        )!!
        assertEquals("Resident", nameKeyed.title)
        assertEquals("im:name:grace resident", nameKeyed.candidate.conversationKey)

        val self = QuickReplyToastArrivalMapper.fromChatEntry(
            chatEntry(fromId = selfId),
            fallbacks,
            selfId,
            canShowNames = false,
            nowMs = 100_500L,
        )!!
        assertEquals("Ada Resident", self.title)

        val group = QuickReplyToastArrivalMapper.fromGroupChatEntry(
            GroupChatEntry(
                id = 11L,
                groupId = groupId,
                fromId = peerId,
                fromName = "Ada Resident",
                text = "meeting at noon",
                timestampMs = 100_000L,
            ),
            groupName = "Builders",
            fallbacks = fallbacks,
            selfId = selfId,
            canShowNames = false,
            nowMs = 100_500L,
        )!!
        assertEquals("Builders", group.title)
        assertEquals("Member: meeting at noon", group.text)

        val conference = QuickReplyToastArrivalMapper.fromConferenceChatEntry(
            ConferenceChatEntry(
                id = 13L,
                sessionId = sessionId,
                fromId = peerId,
                fromName = "Ada Resident",
                text = "can you hear me",
                timestampMs = 100_000L,
            ),
            conferenceTitle = "Ada, Grace",
            fallbacks = fallbacks,
            selfId = selfId,
            canShowNames = false,
            nowMs = 100_500L,
        )!!
        assertEquals("Conference", conference.title)
        assertEquals("Resident: can you hear me", conference.text)
    }
}
