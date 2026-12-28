package app.linkpoint.core.voice

import app.linkpoint.core.FakeHttp
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

class IncomingVoiceCallTest {

    private class FakeDataChannel : VoiceDataChannel {
        override var listener: VoiceDataChannelListener? = null
        override var isOpen: Boolean = true
        override fun send(text: String): Boolean = isOpen
        override fun close() {
            isOpen = false
        }
    }

    private class FakePeer : VoicePeerConnection {
        override var listener: VoicePeerListener? = null
        val channel = FakeDataChannel()
        var closed = false
        override fun createDataChannel(label: String): VoiceDataChannel = channel
        override fun addMicrophoneTrack(): Boolean = true
        override suspend fun createOffer(iceRestart: Boolean): String = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/2\r\n"
        override suspend fun setLocalDescription(sdp: String) = Unit
        override suspend fun setRemoteDescription(sdp: String) = Unit
        override fun setMicrophoneEnabled(enabled: Boolean) = Unit
        override fun close() {
            closed = true
        }
    }

    private class FakeEngine : VoiceEngine {
        val peers = CopyOnWriteArrayList<FakePeer>()
        override fun createPeerConnection(iceServers: List<IceServerConfig>): VoicePeerConnection = FakePeer().also { peers += it }
    }

    private fun fakeVoiceHttp(): FakeHttp = FakeHttp { url, _ ->
        if (url == "https://sim/provision") {
            val reply = mapOf(
                "viewer_session" to "vs-call-1",
                "jsep" to mapOf("type" to "answer", "sdp" to "v=0\r\n"),
            )
            HttpResponse(200, Llsd.toXml(reply).toByteArray())
        } else {
            HttpResponse(200, Llsd.toXml(emptyMap<String, Any?>()).toByteArray())
        }
    }

    private fun sampleInvite(
        channelUri: String = "webrtc://call-chan-1",
        credentials: String = "cred-1",
        isGroupCall: Boolean = false,
    ): IncomingVoiceCall {
        val sessionId = UUID.randomUUID()
        return IncomingVoiceCall(
            callId = sessionId.toString(),
            sessionId = sessionId,
            callerId = UUID.randomUUID(),
            callerName = "Alice Resident",
            sessionName = if (isGroupCall) "Builders Group" else "Alice Resident",
            channelUri = channelUri,
            channelCredentials = credentials,
            isGroupCall = isGroupCall,
            receivedAtMs = 1_000L,
        )
    }

    @Test
    fun `accepting incoming call dismisses ringing state and joins multiagent WebRTC session`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val engine = FakeEngine()
            val controller = VoiceController(
                http = fakeVoiceHttp(),
                scope = scope,
                capabilities = { mapOf("ProvisionVoiceAccountRequest" to "https://sim/provision") },
                incomingCallTimeoutMs = 5_000L,
            ).apply {
                this.engine = engine
            }

            val invite = sampleInvite()
            controller.onIncomingCallInvite(invite)
            assertEquals(invite, controller.incomingCall.value)

            val accepted = controller.acceptIncomingCall(invite.callId)
            assertTrue(accepted)
            assertNull(controller.incomingCall.value)
            assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
            assertEquals("Alice Resident", controller.activeCallLabel.value)
            assertEquals(1, engine.peers.size)

            controller.leave()
            assertEquals(VoiceSessionState.IDLE, controller.state.value)
            assertNull(controller.activeCallLabel.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `accepting incoming call resolves missing credentials via callback`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val controller = VoiceController(
                http = fakeVoiceHttp(),
                scope = scope,
                capabilities = { mapOf("ProvisionVoiceAccountRequest" to "https://sim/provision") },
                incomingCallTimeoutMs = 5_000L,
            ).apply {
                this.engine = FakeEngine()
            }

            val invite = sampleInvite(channelUri = "", credentials = "", isGroupCall = true)
            controller.onIncomingCallInvite(invite)

            var resolverCalled = false
            val accepted = controller.acceptIncomingCall(invite.callId) {
                resolverCalled = true
                "webrtc://resolved-chan" to "resolved-cred"
            }

            assertTrue(resolverCalled)
            assertTrue(accepted)
            assertNull(controller.incomingCall.value)
            assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
            assertEquals("Builders Group", controller.activeCallLabel.value)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `rejecting incoming call dismisses ringing state, emits event, and invokes callback`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val controller = VoiceController(
                http = fakeVoiceHttp(),
                scope = scope,
                capabilities = { emptyMap() },
                incomingCallTimeoutMs = 5_000L,
            )
            val events = CopyOnWriteArrayList<VoiceEvent>()
            val collectJob = scope.launch { controller.events.collect { events += it } }

            val invite = sampleInvite()
            controller.onIncomingCallInvite(invite)

            // Mismatched callId must not reject the active invite.
            assertFalse(controller.rejectIncomingCall("wrong-id"))
            assertNotNull(controller.incomingCall.value)

            var rejectedCall: IncomingVoiceCall? = null
            val rejected = controller.rejectIncomingCall(invite.callId) { rejectedCall = it }
            assertTrue(rejected)
            assertNull(controller.incomingCall.value)
            assertEquals(invite, rejectedCall)
            assertTrue(events.any { it is VoiceEvent.IncomingCallRejected && it.call.callId == invite.callId })

            collectJob.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `incoming call times out and dismisses ringing state automatically`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val controller = VoiceController(
                http = fakeVoiceHttp(),
                scope = scope,
                capabilities = { emptyMap() },
                incomingCallTimeoutMs = 60L,
            )
            val events = CopyOnWriteArrayList<VoiceEvent>()
            val collectJob = scope.launch { controller.events.collect { events += it } }

            val invite = sampleInvite()
            controller.onIncomingCallInvite(invite)
            assertEquals(invite, controller.incomingCall.value)

            delay(180L)
            assertNull(controller.incomingCall.value)
            assertTrue(events.any { it is VoiceEvent.IncomingCallTimedOut && it.call.callId == invite.callId })

            collectJob.cancel()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `disconnect clears pending incoming call`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val controller = VoiceController(
                http = fakeVoiceHttp(),
                scope = scope,
                capabilities = { emptyMap() },
                incomingCallTimeoutMs = 5_000L,
            )
            controller.onIncomingCallInvite(sampleInvite())
            assertNotNull(controller.incomingCall.value)

            controller.onDisconnected()
            assertNull(controller.incomingCall.value)
        } finally {
            scope.cancel()
        }
    }
}
