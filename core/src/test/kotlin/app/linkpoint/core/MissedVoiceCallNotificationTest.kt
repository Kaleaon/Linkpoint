package app.linkpoint.core

import app.linkpoint.core.model.InMemoryNotificationStore
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationCodec
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.PersistedNotifications
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.voice.IncomingVoiceCall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class MissedVoiceCallNotificationTest {

    @Test
    fun `recordMissedVoiceCall persists P2P and group call metadata and survives codec round-trip`() {
        val store = InMemoryNotificationStore()
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(
                http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) },
                scope = sc,
                notificationStore = store,
            )

            val p2pSessionId = UUID.randomUUID()
            val callerId = UUID.randomUUID()
            val p2pCall = IncomingVoiceCall(
                callId = "call-p2p-1",
                sessionId = p2pSessionId,
                callerId = callerId,
                callerName = "Alice Resident",
                sessionName = "Alice Resident",
                isGroupCall = false,
                receivedAtMs = 1_700_000_000_000L,
            )

            val p2pRecord = session.recordMissedVoiceCall(p2pCall)
            assertEquals(NotificationCategory.ACTIONABLE, p2pRecord.category)
            assertEquals(NotificationKind.MISSED_VOICE_CALL, p2pRecord.kind)
            assertEquals(NotificationStatus.UNREAD, p2pRecord.status)
            assertEquals("Alice Resident", p2pRecord.title)
            assertEquals("Missed voice call", p2pRecord.subtitle)
            assertEquals(callerId.toString(), p2pRecord.senderId)
            assertEquals("Alice Resident", p2pRecord.senderName)
            assertEquals(p2pSessionId.toString(), p2pRecord.voiceSessionId)
            assertFalse(p2pRecord.voiceIsGroupCall)
            assertFalse("Missed voice calls must survive app restarts", p2pRecord.sessionBound)

            val groupSessionId = UUID.randomUUID()
            val groupCallerId = UUID.randomUUID()
            val groupCall = IncomingVoiceCall(
                callId = "call-group-1",
                sessionId = groupSessionId,
                callerId = groupCallerId,
                callerName = "Bob Builder",
                sessionName = "Builders Guild",
                isGroupCall = true,
                receivedAtMs = 1_700_000_005_000L,
            )

            val groupRecord = session.recordMissedVoiceCall(groupCall)
            assertEquals(NotificationKind.MISSED_VOICE_CALL, groupRecord.kind)
            assertEquals("Builders Guild", groupRecord.title)
            assertEquals("Missed group voice call · Bob Builder", groupRecord.subtitle)
            assertEquals(groupSessionId.toString(), groupRecord.voiceSessionId)
            assertEquals(groupCallerId.toString(), groupRecord.senderId)
            assertTrue(groupRecord.voiceIsGroupCall)
            assertFalse(groupRecord.sessionBound)

            assertEquals(2, session.notifications.value.size)
            assertEquals(2, session.unreadNotificationCount.value)

            val encoded = NotificationCodec.encode(PersistedNotifications(items = session.notifications.value))
            val decoded = NotificationCodec.decode(encoded)
            assertNotNull(decoded)
            assertEquals(2, decoded!!.items.size)
            val decodedGroup = decoded.items.first { it.referenceId == "call-group-1" }
            assertEquals(NotificationKind.MISSED_VOICE_CALL, decodedGroup.kind)
            assertEquals(groupSessionId.toString(), decodedGroup.voiceSessionId)
            assertTrue(decodedGroup.voiceIsGroupCall)
            val decodedP2p = decoded.items.first { it.referenceId == "call-p2p-1" }
            assertEquals(p2pSessionId.toString(), decodedP2p.voiceSessionId)
            assertFalse(decodedP2p.voiceIsGroupCall)
        } finally {
            sc.cancel()
        }
    }
}
