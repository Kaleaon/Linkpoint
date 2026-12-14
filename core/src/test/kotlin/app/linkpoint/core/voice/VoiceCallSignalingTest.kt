package app.linkpoint.core.voice

import app.linkpoint.core.FakeHttp
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.net.HttpResponse
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for `ChatSessionRequest` LLSD response parsing (`voice_channel_info`),
 * `VoiceChannelInfo.parse`, and spatial voice moderation visibility gating.
 */
class VoiceCallSignalingTest {

    @Test
    fun voiceChannelInfoParsesStandardAndFallbackKeys() {
        val standard = VoiceChannelInfo.parse(
            mapOf(
                "channel" to "sip:group-123@voice.secondlife.com",
                "credentials" to "secret-token",
            ),
        )
        assertNotNull(standard)
        assertEquals("sip:group-123@voice.secondlife.com", standard!!.channel)
        assertEquals("secret-token", standard.credentials)

        val fallback = VoiceChannelInfo.parse(
            mapOf(
                "channel_uri" to "sip:p2p-456@voice.secondlife.com",
                "channel_credentials" to "p2p-token",
            ),
        )
        assertNotNull(fallback)
        assertEquals("sip:p2p-456@voice.secondlife.com", fallback!!.channel)
        assertEquals("p2p-token", fallback.credentials)

        assertNull(VoiceChannelInfo.parse(mapOf("channel" to "", "credentials" to "tok")))
        assertNull(VoiceChannelInfo.parse(mapOf("channel" to "sip:only")))
        assertNull(VoiceChannelInfo.parse(null))
    }

    @Test
    fun postChatSessionRequestParsesVoiceChannelInfoFromLlsdResponse() = runBlocking {
        val postedBodies = CopyOnWriteArrayList<String>()
        val sessionId = UUID.fromString("44444444-4444-4444-4444-444444444444")
        val targetAgent = UUID.fromString("55555555-5555-5555-5555-555555555555")
        val llsdReply = Llsd.toXml(
            mapOf(
                "session_id" to sessionId,
                "voice_channel_info" to mapOf(
                    "channel" to "sip:builders-guild@voice.example",
                    "credentials" to "guild-cred-99",
                ),
            ),
        )
        val http = FakeHttp { url, body ->
            postedBodies += body
            if (url == "https://sim/chat-session") {
                HttpResponse(200, llsdReply.toByteArray())
            } else {
                HttpResponse(500, ByteArray(0))
            }
        }
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(scope = sc, http = http)

            val res = session.postChatSessionRequest(
                capUrl = "https://sim/chat-session",
                method = "call",
                groupSessionId = sessionId,
                params = listOf(targetAgent),
            )
            assertTrue(res.ok)
            assertNotNull(res.voiceChannelInfo)
            assertEquals("sip:builders-guild@voice.example", res.voiceChannelInfo!!.channel)
            assertEquals("guild-cred-99", res.voiceChannelInfo.credentials)
            assertTrue(postedBodies.single().contains("<string>call</string>"))
            assertTrue(postedBodies.single().contains(sessionId.toString()))
            assertTrue(postedBodies.single().contains(targetAgent.toString()))

            val failed = session.postChatSessionRequest(
                capUrl = "https://sim/unknown",
                method = "call",
                groupSessionId = sessionId,
            )
            assertFalse(failed.ok)
            assertNull(failed.voiceChannelInfo)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun parseChatSessionResponseHandlesEmptyAndMalformedXmlGracefully() {
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(scope = sc, http = FakeHttp { _, _ -> HttpResponse(200, ByteArray(0)) })
            val (emptyBody, emptyInfo) = session.parseChatSessionResponse(ByteArray(0))
            assertNull(emptyBody)
            assertNull(emptyInfo)

            val (badBody, badInfo) = session.parseChatSessionResponse("<not-valid-llsd".toByteArray())
            assertNull(badBody)
            assertNull(badInfo)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun moderationVisibilityGatesOnSpatialChannelAndRoleEligibility() {
        val self = UUID.fromString("66666666-6666-6666-6666-666666666666")
        val other = UUID.fromString("77777777-7777-7777-7777-777777777777")
        val groupId = UUID.fromString("88888888-8888-8888-8888-888888888888")

        val restrictedOwnerParcel = VoiceModeration.ParcelView.fromFlags(
            localId = 10,
            parcelFlags = VoiceModeration.PARCEL_FLAG_ALLOW_VOICE_CHAT,
            ownerId = self,
            groupId = null,
            isGroupOwned = false,
        )!!
        val ownerSpatialCtx = VoiceModeration.Context(
            regionWebRtcEnabled = true,
            isSpatialChannel = true,
            voiceConnected = true,
            parcel = restrictedOwnerParcel,
            isGodlike = false,
            isEstateManager = false,
            regionOwnerId = other,
            localAgentId = self,
            hasGroupPower = { _, _ -> false },
        )
        assertTrue("Parcel owner must see spatial moderation on spatial channel", VoiceModeration.isNearbyChatModerator(ownerSpatialCtx))
        assertFalse(
            "Spatial moderation must NEVER appear on multiagent calls",
            VoiceModeration.isNearbyChatModerator(ownerSpatialCtx.copy(isSpatialChannel = false)),
        )

        val groupParcel = VoiceModeration.ParcelView.fromFlags(
            localId = 11,
            parcelFlags = VoiceModeration.PARCEL_FLAG_ALLOW_VOICE_CHAT,
            ownerId = groupId,
            groupId = groupId,
            isGroupOwned = true,
        )!!
        assertTrue(
            "Group officer with GP_SESSION_MODERATOR may moderate group-owned parcel",
            VoiceModeration.isNearbyChatModerator(
                ownerSpatialCtx.copy(
                    parcel = groupParcel,
                    hasGroupPower = { gid, p -> gid == groupId && (p and VoiceModeration.GP_SESSION_MODERATOR) != 0L },
                ),
            ),
        )
        assertFalse(
            "Non-officer group member cannot moderate group-owned parcel",
            VoiceModeration.isNearbyChatModerator(ownerSpatialCtx.copy(parcel = groupParcel)),
        )
    }
}
