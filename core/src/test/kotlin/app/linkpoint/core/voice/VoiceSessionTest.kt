package app.linkpoint.core.voice

import app.linkpoint.core.FakeHttp
import app.linkpoint.core.FakeSim
import app.linkpoint.core.TestSignal
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.awaitState
import app.linkpoint.core.awaitStateValue
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.recordIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** The voice session state machine against a fake engine and fake caps — no network, no sockets. */
class VoiceSessionTest {

    private class FakeDataChannel : VoiceDataChannel {
        override var listener: VoiceDataChannelListener? = null
        private var openState: Boolean = false
        override var isOpen: Boolean
            get() {
                if (closed && throwAfterClose) throw IllegalStateException("DataChannel has been disposed.")
                return openState
            }
            set(value) {
                openState = value
            }
        val sent = CopyOnWriteArrayList<String>()
        val signal = TestSignal()

        @Volatile var closed = false

        @Volatile var throwAfterClose = false
        var onClose: (() -> Unit)? = null
        override fun send(text: String): Boolean {
            if (closed && throwAfterClose) throw IllegalStateException("DataChannel has been disposed.")
            if (!openState) return false
            sent += text
            signal.signal()
            return true
        }
        override fun close() {
            closed = true
            openState = false
            onClose?.invoke()
            signal.signal()
        }
        fun open() {
            openState = true
            listener?.onOpen()
        }
        fun incoming(text: String) = listener?.onMessage(text)
    }

    private class FakePeer : VoicePeerConnection {
        override var listener: VoicePeerListener? = null
        val calls = CopyOnWriteArrayList<String>()
        val channel = FakeDataChannel()
        val signal = TestSignal()
        var localSdp: String? = null
        var remoteSdp: String? = null
        var updatedIceServers: List<IceServerConfig>? = null
        var micEnabled: Boolean? = null
        var micCaptureAttached: Boolean = true

        @Volatile var focusSuspended: Boolean = false

        @Volatile var reacquireSucceeds: Boolean = true
        var resumeFocusCalls: Int = 0

        @Volatile var closed = false
        var onClose: (() -> Unit)? = null
        var restartIceCount = 0
        var createOfferIceRestartCount = 0
        val offerIceRestartFlags = CopyOnWriteArrayList<Boolean>()

        /** Hook fired inside createOffer, to gather ICE before the answer exists. */
        var duringOffer: (() -> Unit)? = null

        /** Optional suspending hook inside createOffer for concurrency/failure testing. */
        var suspendOfferHook: (suspend (Boolean) -> String)? = null

        override fun createDataChannel(label: String): VoiceDataChannel {
            calls += "createDataChannel:$label"
            return channel
        }
        override fun addMicrophoneTrack(): Boolean {
            calls += "addMicrophoneTrack"
            return micCaptureAttached
        }
        override suspend fun createOffer(iceRestart: Boolean): String {
            calls += if (iceRestart) "createOffer:iceRestart" else "createOffer"
            offerIceRestartFlags += iceRestart
            if (iceRestart) createOfferIceRestartCount++
            signal.signal()
            duringOffer?.invoke()
            suspendOfferHook?.let { return it(iceRestart) }
            return if (iceRestart) RESTART_OFFER_SDP else OFFER_SDP
        }
        override suspend fun setLocalDescription(sdp: String) {
            calls += "setLocalDescription"
            localSdp = sdp
            signal.signal()
        }
        override fun updateIceServers(iceServers: List<IceServerConfig>) {
            calls += "updateIceServers"
            updatedIceServers = iceServers
            signal.signal()
        }
        override suspend fun setRemoteDescription(sdp: String) {
            calls += "setRemoteDescription"
            remoteSdp = sdp
            signal.signal()
        }
        override fun setMicrophoneEnabled(enabled: Boolean) {
            micEnabled = enabled
        }
        override fun resumeAudioFocus(): Boolean {
            resumeFocusCalls++
            if (closed) return false
            if (reacquireSucceeds) {
                focusSuspended = false
                listener?.onAudioFocusSuspendedChanged(false)
                return true
            }
            focusSuspended = true
            listener?.onAudioFocusSuspendedChanged(true)
            return false
        }
        fun simulateFocusSuspended(suspended: Boolean) {
            focusSuspended = suspended
            if (suspended) {
                micEnabled = false
            }
            listener?.onAudioFocusSuspendedChanged(suspended)
        }
        override fun restartIce() {
            calls += "restartIce"
            restartIceCount++
            signal.signal()
        }
        override fun close() {
            closed = true
            onClose?.invoke()
            signal.signal()
        }
        fun iceCandidate(candidate: String) = listener?.onIceCandidate(VoiceCandidate(candidate, "0", 0))
        fun iceComplete() = listener?.onIceGatheringComplete()
        fun iceDisconnected() = listener?.onIceConnectionDisconnected()
        fun iceConnected() = listener?.onIceConnectionConnected()
        fun iceFailed() = listener?.onIceConnectionFailed()
    }

    private class FakeEngine : VoiceEngine {
        val peers = CopyOnWriteArrayList<FakePeer>()
        val signal = TestSignal()
        var lastIceServers: List<IceServerConfig>? = null
        var configure: (FakePeer) -> Unit = {}
        val appliedProcessing = CopyOnWriteArrayList<VoiceProcessingSettings>()
        override fun applyVoiceProcessing(settings: VoiceProcessingSettings) {
            appliedProcessing += settings
        }
        override fun createPeerConnection(iceServers: List<IceServerConfig>): VoicePeerConnection {
            lastIceServers = iceServers
            val peer = FakePeer()
            configure(peer)
            peers += peer
            signal.signal()
            return peer
        }
    }

    private val caps = mapOf(
        "ProvisionVoiceAccountRequest" to "https://sim/provision",
        "ParcelVoiceInfoRequest" to "https://sim/parcelvoice",
        "VoiceSignalingRequest" to "https://sim/signaling",
    )

    private val parcelReply = mapOf(
        "parcel_local_id" to 42,
        "region_name" to "Test Region",
        "voice_credentials" to mapOf(
            "channel_uri" to "sip:channel",
            "channel_credentials" to "cred",
            "voice_server_type" to "webrtc",
        ),
    )

    private val answerReply = mapOf(
        "viewer_session" to "vs-123",
        "jsep" to mapOf("type" to "answer", "sdp" to ANSWER_SDP),
        "ice_servers" to listOf(mapOf("urls" to listOf("stun:server.example:3478"))),
    )

    private val reofferAnswerReply = mapOf(
        "jsep" to mapOf("type" to "answer", "sdp" to REOFFER_ANSWER_SDP),
    )

    private fun ok(map: Map<String, Any?>) = HttpResponse(200, Llsd.toXml(map).toByteArray())

    private fun http(
        parcel: Map<String, Any?> = parcelReply,
        provisionStatus: Int = 200,
        reofferStatus: Int = 200,
        reofferBody: Map<String, Any?>? = reofferAnswerReply,
    ) = FakeHttp { url, body ->
        when {
            url == "https://sim/parcelvoice" -> ok(parcel)

            url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())

            url == "https://sim/provision" -> if (provisionStatus == 200) ok(answerReply) else HttpResponse(provisionStatus, ByteArray(0))

            url == "https://sim/signaling" && body.contains("<key>jsep</key>") ->
                if (reofferStatus == 200 && reofferBody != null) ok(reofferBody) else HttpResponse(reofferStatus, ByteArray(0))

            url == "https://sim/signaling" -> ok(emptyMap())

            else -> HttpResponse(404, ByteArray(0))
        }
    }

    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private fun session(http: FakeHttp, engine: FakeEngine, sc: CoroutineScope) = VoiceChannelSession(
        signaling = VoiceSignaling(http),
        caps = { caps },
        engine = engine,
        parentScope = sc,
        gridKey = { "agni" },
        trickleFlushIntervalMs = 20,
        spatialIntervalMs = 20,
    )

    private fun bodies(http: FakeHttp, url: String): List<Map<String, Any?>> = http.requests.filter { it.first == url }.map { Llsd.parseXml(it.second).asLlsdMap()!! }

    @Test fun joinLocalConnectsInTheMandatoryOrder() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)

        assertEquals(VoiceSessionState.CONNECTED, s.state.value)
        val peer = engine.peers.single()
        // SLData exists before the offer; the mic track too; provisioned ICE servers apply before remote SDP.
        assertEquals(
            listOf("createDataChannel:SLData", "addMicrophoneTrack", "createOffer", "setLocalDescription", "updateIceServers", "setRemoteDescription"),
            peer.calls,
        )
        // The offer was munged before it was applied locally and before it was provisioned.
        assertTrue(peer.localSdp!!.contains("a=rtpmap:111 opus/48000/2"))
        assertTrue(peer.localSdp!!.contains("stereo=1"))
        // (Line endings normalised: LLSD XML transport does that, as for the real viewer.)
        assertEquals(ANSWER_SDP.replace("\r\n", "\n"), peer.remoteSdp!!.replace("\r\n", "\n"))
        val provision = bodies(http, "https://sim/provision").single()
        assertEquals("local", provision["channel_type"])
        assertEquals(42, provision["parcel_local_id"])
        assertEquals("webrtc", provision["voice_server_type"])
        // The provisioned SDP is the munged offer (compared line-ending-insensitively:
        // LLSD XML transport normalises CRLF, as it does for the real viewer too).
        assertEquals(
            peer.localSdp!!.replace("\r\n", "\n"),
            (provision["jsep"].asLlsdMap()!!["sdp"] as String).replace("\r\n", "\n"),
        )
        // The parcel was asked before provisioning.
        assertEquals("https://sim/parcelvoice", http.requests.first().first)
        assertEquals(42, s.parcelVoice.value!!.parcelLocalId)
        assertEquals(listOf("stun:server.example:3478"), peer.updatedIceServers!!.single().urls)
        // Grid STUN defaults configured the peer connection.
        assertEquals(3, engine.lastIceServers!!.size)
        s.leave()
        sc.cancel()
    }

    @Test fun candidatesGatheredBeforeTheAnswerTrickleOnlyAfterProvisioning() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        engine.configure = { peer -> peer.duringOffer = { peer.iceCandidate("candidate:early") } }
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)

        http.requestSignal.awaitCondition(what = "signaling trickle") {
            bodies(http, "https://sim/signaling").isNotEmpty()
        }
        val trickle = bodies(http, "https://sim/signaling").first()
        assertEquals("vs-123", trickle["viewer_session"])
        val candidates = trickle["candidates"] as List<*>
        assertEquals("candidate:early", candidates[0].asLlsdMap()!!["candidate"])
        // Provisioning strictly precedes the first trickle.
        val urls = http.requests.map { it.first }
        assertTrue(urls.indexOf("https://sim/provision") < urls.indexOf("https://sim/signaling"))
        s.leave()
        sc.cancel()
    }

    @Test fun gatheringCompletionSendsTheSentinelAlone() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        engine.peers.single().iceComplete()
        http.requestSignal.awaitCondition(what = "ICE completion sentinel") {
            bodies(http, "https://sim/signaling").any { it["candidate"].asLlsdMap()?.get("completed") == true }
        }
        val sentinel = bodies(http, "https://sim/signaling").first { it["candidate"].asLlsdMap()?.get("completed") == true }
        assertFalse(sentinel.containsKey("candidates"))
        s.leave()
        sc.cancel()
    }

    @Test fun joinFrameFollowsChannelOpenAndPrimarySwapResends() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val channel = engine.peers.single().channel
        channel.open()
        channel.signal.awaitCondition(what = "join primary=true frame") { channel.sent.any { it == "{\"j\":{\"p\":true}}" } }
        s.setPrimary(false)
        channel.signal.awaitCondition(what = "join primary=false frame") { channel.sent.any { it == "{\"j\":{\"p\":false}}" } }
        s.leave()
        sc.cancel()
    }

    @Test fun inboundFramesDriveTheParticipantList() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val channel = engine.peers.single().channel
        channel.open()
        val peerId = UUID(7, 8)
        channel.incoming("{\"$peerId\":{\"j\":{\"p\":true}}}")
        val _ = s.participants.awaitState(what = "participant joined") { it.containsKey(peerId) }
        channel.incoming("{\"$peerId\":{\"p\":40.0,\"V\":true}}")
        val p = s.participants.awaitStateValue(what = "participant speaking") { it[peerId]?.takeIf { p -> p.speaking } }
        assertEquals(0.38f, p.level, 0.001f)
        channel.incoming("{\"m\":{\"$peerId\":true}}")
        val _ = s.participants.awaitState(what = "participant muted") { it[peerId]?.muted == true }
        channel.incoming("{\"$peerId\":{\"l\":true}}")
        val _ = s.participants.awaitState(what = "participants empty") { it.isEmpty() }
        s.leave()
        sc.cancel()
    }

    @Test fun spatialUpdatesFlowOnTheTicker() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val channel = engine.peers.single().channel
        channel.open()
        val pos = SlData.GlobalPos(100, 200, 300)
        val heading = SlData.Heading(0, 0, 0, 100)
        s.updateSpatial(pos, heading, pos, heading)
        channel.signal.awaitCondition(what = "spatial frame") { channel.sent.any { it.startsWith("{\"sp\":") } }
        s.leave()
        sc.cancel()
    }

    @Test fun leaveSendsLogoutAndIsIdempotent() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val peer = engine.peers.single()
        peer.channel.open()
        peer.channel.signal.awaitCondition(what = "join frame") { peer.channel.sent.any { it.contains("\"p\":true") } }
        s.leave()
        assertEquals(VoiceSessionState.CLOSED, s.state.value)
        assertTrue(peer.closed)
        assertTrue(peer.channel.sent.contains("{\"l\":true}"))
        val logouts = bodies(http, "https://sim/provision").filter { it["logout"] == true }
        assertEquals(1, logouts.size)
        assertEquals("vs-123", logouts.single()["viewer_session"])
        val before = http.requests.size
        s.leave()
        assertEquals(before, http.requests.size)
        sc.cancel()
    }

    @Test fun provisionFailureFailsTheSessionAndClosesThePeer() = runBlocking {
        val http = http(provisionStatus = 500)
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        try {
            s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
            fail("join should have thrown")
        } catch (e: VoiceException) {
            // expected
        }
        assertEquals(VoiceSessionState.FAILED, s.state.value)
        assertNotNull(s.failure.value)
        assertTrue(engine.peers.single().closed)
        sc.cancel()
    }

    @Test fun parcelVoiceDisabledFailsBeforeAnyEngineWork() = runBlocking {
        val disabled = parcelReply.toMutableMap()
        disabled["voice_credentials"] = mapOf("channel_uri" to "", "channel_credentials" to "", "voice_server_type" to "webrtc")
        val http = http(parcel = disabled)
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        try {
            s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
            fail("join should have thrown")
        } catch (e: VoiceException) {
            assertTrue(e.message!!.contains("disabled"))
        }
        assertTrue(engine.peers.isEmpty())
        sc.cancel()
    }

    @Test fun aVivoxParcelRefusesTheJoin() = runBlocking {
        val vivox = parcelReply.toMutableMap()
        vivox["voice_credentials"] = mapOf("channel_uri" to "sip:channel", "channel_credentials" to "cred", "voice_server_type" to "vivox")
        val http = http(parcel = vivox)
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        try {
            s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
            fail("join should have thrown")
        } catch (e: VoiceException) {
            // expected
        }
        assertTrue(engine.peers.isEmpty())
        sc.cancel()
    }

    @Test fun theGateRefusesBeforeAnythingIsTouched() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        try {
            s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.Unavailable("vivox region"))
            fail("join should have thrown")
        } catch (e: VoiceException) {
            assertEquals("vivox region", e.message)
        }
        assertEquals(VoiceSessionState.FAILED, s.state.value)
        assertTrue(engine.peers.isEmpty())
        assertTrue(http.requests.isEmpty())
        sc.cancel()
    }

    @Test fun iceFailureTearsTheSessionDownWithALogout() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        engine.peers.single().iceFailed()
        val _ = s.state.awaitState(what = "FAILED state") { it == VoiceSessionState.FAILED }
        http.requestSignal.awaitCondition(what = "logout provision") {
            bodies(http, "https://sim/provision").any { it["logout"] == true }
        }
        engine.peers.single().signal.awaitCondition(what = "peer closed") { engine.peers.single().closed }
        assertTrue(engine.peers.single().closed)
        sc.cancel()
    }

    @Test fun multiagentProvisioningSkipsTheParcel() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Multiagent("chan-1", "cred-1"), primary = true, availability = VoiceAvailability.WebRtc)
        assertEquals(VoiceSessionState.CONNECTED, s.state.value)
        assertTrue(http.requests.none { it.first == "https://sim/parcelvoice" })
        val provision = bodies(http, "https://sim/provision").single { it["logout"] != true }
        assertEquals("multiagent", provision["channel_type"])
        assertEquals("chan-1", provision["channel"])
        assertEquals("cred-1", provision["credentials"])
        s.leave()
        sc.cancel()
    }

    @Test fun microphoneStateSetBeforeJoinIsAppliedToThePeer() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        s.setMicrophoneEnabled(false)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        assertEquals(false, engine.peers.single().micEnabled)
        s.leave()
        sc.cancel()
    }

    @Test fun controllerRefusesWithoutAnEngineAndAppliesTheGate() = runBlocking {
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))
                url == "https://sim/parcelvoice" -> ok(parcelReply)
                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())
                url == "https://sim/provision" -> ok(answerReply)
                url == "https://sim/signaling" -> ok(emptyMap())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val controller = VoiceController(http, sc) { caps }
        try {
            controller.joinLocal()
            fail("join should have thrown")
        } catch (e: VoiceException) {
            assertTrue(e.message!!.contains("No voice engine"))
        }
        controller.onRegionEntered("https://sim/seed")
        assertEquals(VoiceAvailability.WebRtc, controller.availability.value)

        val engine = FakeEngine()
        controller.engine = engine
        controller.joinLocal()
        val _ = controller.state.awaitState(what = "CONNECTED state") { it == VoiceSessionState.CONNECTED }
        controller.leave()
        assertEquals(VoiceSessionState.IDLE, controller.state.value)
        sc.cancel()
    }

    // ---- U-62 moderation verbs, self-mute, and processing settings ----

    private val modCaps = caps + ("SpatialVoiceModerationRequest" to "https://sim/moderate")

    private fun modHttp() = FakeHttp { url, body ->
        when {
            url == "https://sim/parcelvoice" -> ok(parcelReply)
            url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())
            url == "https://sim/provision" -> ok(answerReply)
            url == "https://sim/signaling" -> ok(emptyMap())
            url == "https://sim/moderate" -> ok(emptyMap())
            else -> HttpResponse(404, ByteArray(0))
        }
    }

    private fun modSession(http: FakeHttp, engine: FakeEngine, sc: CoroutineScope, local: UUID? = null) = VoiceChannelSession(
        signaling = VoiceSignaling(http),
        caps = { modCaps },
        engine = engine,
        parentScope = sc,
        gridKey = { "agni" },
        trickleFlushIntervalMs = 20,
        spatialIntervalMs = 20,
        localAgentId = local,
    )

    @Test fun moderateVerbsPostTheFourOperands() = runBlocking {
        val http = modHttp()
        val engine = FakeEngine()
        val sc = scope()
        val s = modSession(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val target = UUID(21, 22)
        assertTrue(s.moderateMute(target))
        assertTrue(s.moderateUnmute(target))
        assertTrue(s.moderateMuteAll())
        assertTrue(s.moderateUnmuteAll())
        val posts = bodies(http, "https://sim/moderate")
        assertEquals(listOf("mute", "unmute", "mute_all", "unmute_all"), posts.map { it["operand"] })
        assertEquals(target, posts[0]["agent_id"])
        assertEquals(target, posts[1]["agent_id"])
        assertFalse(posts[2].containsKey("agent_id"))
        assertFalse(posts[3].containsKey("agent_id"))
        s.leave()
        sc.cancel()
    }

    @Test fun moderateVerbsFalseWithoutTheCap() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc) // class caps: no moderation cap
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        assertFalse(s.moderateMute(UUID(1, 2)))
        assertFalse(s.moderateMuteAll())
        assertTrue(http.requests.none { it.first == "https://sim/moderate" })
        s.leave()
        sc.cancel()
    }

    @Test fun selfModeratorMuteCutsMicAndEmitsEvent() = runBlocking {
        val http = modHttp()
        val engine = FakeEngine()
        val sc = scope()
        val self = UUID(31, 32)
        val s = modSession(http, engine, sc, local = self)
        val seen = s.events.recordIn(sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val channel = engine.peers.single().channel
        channel.open()
        channel.incoming("{\"$self\":{\"j\":{\"p\":true}}}")
        val _ = s.participants.awaitState(what = "self participant") { it.containsKey(self) }
        channel.incoming("{\"m\":{\"$self\":true}}")
        val _ = seen.awaitState(timeoutMs = 30_000, what = "SelfModeratorMuted(true)") {
            it.any { e -> e == VoiceEvent.SelfModeratorMuted(true) }
        }
        assertEquals(false, engine.peers.single().micEnabled)
        assertTrue(s.participants.value[self]!!.muted)
        channel.incoming("{\"m\":{\"$self\":false}}")
        val _ = seen.awaitState(timeoutMs = 30_000, what = "SelfModeratorMuted(false)") {
            it.any { e -> e == VoiceEvent.SelfModeratorMuted(false) }
        }
        // Unmute never re-enables the microphone: the user presses push-to-talk again.
        assertEquals(false, engine.peers.single().micEnabled)
        // A repeat of the same value emits no second event.
        channel.incoming("{\"m\":{\"$self\":false}}")
        delay(100)
        assertEquals(1, seen.value.count { it == VoiceEvent.SelfModeratorMuted(false) })
        s.leave()
        sc.cancel()
    }

    @Test fun moderatorMuteBeforeJoinIsAppliedOnJoin() = runBlocking {
        val http = modHttp()
        val engine = FakeEngine()
        val sc = scope()
        val peer = UUID(41, 42)
        val s = modSession(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val channel = engine.peers.single().channel
        channel.open()
        channel.incoming("{\"m\":{\"$peer\":true}}")
        delay(100)
        assertNull(s.participants.value[peer]) // no phantom participant
        channel.incoming("{\"$peer\":{\"j\":{\"p\":true}}}")
        val p = s.participants.awaitStateValue(what = "muted participant") { it[peer]?.takeIf { p -> p.muted } }
        assertTrue(p.muted)
        s.leave()
        sc.cancel()
    }

    @Test fun selfMuteBeforeJoinFiresOnJoin() = runBlocking {
        val http = modHttp()
        val engine = FakeEngine()
        val sc = scope()
        val self = UUID(51, 52)
        val s = modSession(http, engine, sc, local = self)
        val seen = s.events.recordIn(sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val channel = engine.peers.single().channel
        channel.open()
        // The moderator muted us before our participant frame arrived.
        channel.incoming("{\"m\":{\"$self\":true}}")
        delay(100)
        assertTrue(seen.value.none { it is VoiceEvent.SelfModeratorMuted })
        channel.incoming("{\"$self\":{\"j\":{\"p\":true}}}")
        val _ = seen.awaitState(timeoutMs = 30_000, what = "SelfModeratorMuted(true)") {
            it.any { e -> e == VoiceEvent.SelfModeratorMuted(true) }
        }
        assertEquals(false, engine.peers.single().micEnabled)
        s.leave()
        sc.cancel()
    }

    @Test fun moderatorMuteOnMultiagentDoesNotCutMic() = runBlocking {
        val http = modHttp()
        val engine = FakeEngine()
        val sc = scope()
        val self = UUID(61, 62)
        val s = modSession(http, engine, sc, local = self)
        val seen = s.events.recordIn(sc)
        s.join(VoiceChannelSpec.Multiagent("chan-1", "cred-1"), primary = true, availability = VoiceAvailability.WebRtc)
        val channel = engine.peers.single().channel
        channel.open()
        channel.incoming("{\"$self\":{\"j\":{\"p\":true}}}")
        val _ = s.participants.awaitState(what = "self participant") { it.containsKey(self) }
        channel.incoming("{\"m\":{\"$self\":true}}")
        val _ = s.participants.awaitState(what = "self muted") { it[self]?.muted == true }
        // The proximal-channel rule only: group calls never cut the mic or notify.
        assertEquals(true, engine.peers.single().micEnabled)
        assertTrue(seen.value.none { it is VoiceEvent.SelfModeratorMuted })
        s.leave()
        sc.cancel()
    }

    @Test fun voiceProcessingSettingsReachTheEngine() = runBlocking {
        val http = modHttp()
        val engine = FakeEngine()
        val sc = scope()
        val s = modSession(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        assertEquals(listOf(VoiceProcessingSettings.DEFAULT), engine.appliedProcessing)
        val custom = VoiceProcessingSettings(echoCancellation = false, noiseSuppressionLevel = 1)
        s.applyVoiceProcessing(custom)
        assertEquals(listOf(VoiceProcessingSettings.DEFAULT, custom), engine.appliedProcessing)
        s.leave()
        sc.cancel()
    }

    // ---- WebRTC voice parity: TURN caching/retry, spatial frames, auto-rejoin, multiagent, reactive mute ----

    private val turnAnswerReply = mapOf(
        "viewer_session" to "vs-turn-1",
        "jsep" to mapOf("type" to "answer", "sdp" to ANSWER_SDP),
        "ice_servers" to listOf(
            mapOf(
                "urls" to listOf("turn:relay.secondlife.io:3478?transport=udp"),
                "username" to "turn-user",
                "credential" to "turn-pass",
            ),
        ),
    )

    private fun parcelReplyFor(localId: Int, channelUri: String, serverType: String = "webrtc"): Map<String, Any?> = mapOf(
        "parcel_local_id" to localId,
        "region_name" to "Test Region",
        "voice_credentials" to mapOf(
            "channel_uri" to channelUri,
            "channel_credentials" to "cred-$localId",
            "voice_server_type" to serverType,
        ),
    )

    @Test fun turnServersAreAppliedAndCachedForSubsequentJoins() = runBlocking {
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))
                url == "https://sim/parcelvoice" -> ok(parcelReply)
                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())
                url == "https://sim/provision" -> ok(turnAnswerReply)
                url == "https://sim/signaling" -> ok(emptyMap())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(http, sc) { caps }.apply {
            this.engine = engine
            gridKey = "agni"
        }
        controller.onRegionEntered("https://sim/seed")

        // First join: starts with grid STUN defaults, then applies TURN via updateIceServers.
        controller.joinLocal()
        val firstPeer = engine.peers[0]
        assertEquals(3, engine.lastIceServers!!.size)
        assertEquals("turn:relay.secondlife.io:3478?transport=udp", firstPeer.updatedIceServers!!.single().urls.single())
        assertEquals("turn-user", firstPeer.updatedIceServers!!.single().username)
        assertEquals("turn-pass", firstPeer.updatedIceServers!!.single().credential)

        // Second join: reuses cached TURN servers directly in createPeerConnection.
        controller.leave()
        controller.joinLocal()
        assertEquals(2, engine.peers.size)
        assertEquals("turn:relay.secondlife.io:3478?transport=udp", engine.lastIceServers!!.single().urls.single())
        controller.leave()
        sc.cancel()
    }

    @Test fun iceFailureWithoutCachedTurnRetriesOnceWithProvisionedServers() = runBlocking {
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))
                url == "https://sim/parcelvoice" -> ok(parcelReply)
                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())
                url == "https://sim/provision" -> ok(turnAnswerReply)
                url == "https://sim/signaling" -> ok(emptyMap())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(http, sc) { caps }.apply {
            this.engine = engine
            gridKey = "agni"
        }
        controller.onRegionEntered("https://sim/seed")
        controller.joinLocal()
        assertEquals(1, engine.peers.size)
        assertEquals(3, engine.lastIceServers!!.size)

        // First ICE failure triggers a single automatic retry using the cached TURN servers.
        engine.peers[0].iceFailed()
        engine.signal.awaitCondition(what = "2nd peer created") { engine.peers.size == 2 }
        val _ = controller.state.awaitState(what = "CONNECTED after retry") { it == VoiceSessionState.CONNECTED }
        assertEquals("turn:relay.secondlife.io:3478?transport=udp", engine.lastIceServers!!.single().urls.single())

        // A second ICE failure does NOT loop infinitely; the session ends FAILED.
        engine.peers[1].iceFailed()
        val _ = controller.state.awaitState(what = "FAILED after 2nd ICE failure") { it == VoiceSessionState.FAILED }
        delay(100)
        assertEquals(2, engine.peers.size)
        controller.leave()
        sc.cancel()
    }

    @Test fun spatialFramesSkipUnchangedAndEncodeRegionHandleAndHeadings() = runBlocking {
        val handle = (256_000L shl 32) or 512_000L
        val globalPos = SlData.GlobalPos.fromRegionHandle(handle, 128.5f, 64.25f, 22.0f)
        assertEquals(SlData.GlobalPos(25_612_850, 51_206_425, 2_200), globalPos)

        val east = SlData.Heading.fromYaw(0f)
        assertEquals(SlData.Heading(0, 0, 0, 100), east)
        val north = SlData.Heading.fromYaw((Math.PI / 2.0).toFloat())
        assertEquals(SlData.Heading(0, 0, 71, 71), north)
        val camEast = SlData.Heading.fromForward(1f, 0f, 0f)
        assertEquals(SlData.Heading(0, 0, 0, 100), camEast)

        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val channel = engine.peers.single().channel
        channel.open()

        s.updateSpatial(globalPos, east, globalPos, camEast)
        channel.signal.awaitCondition(what = "first spatial frame") { channel.sent.any { it.startsWith("{\"sp\":") } }
        val sentAfterFirst = channel.sent.count { it.startsWith("{\"sp\":") }
        // Re-offering identical coordinates must not send duplicate spatial frames.
        s.updateSpatial(globalPos, east, globalPos, camEast)
        delay(80)
        assertEquals(sentAfterFirst, channel.sent.count { it.startsWith("{\"sp\":") })

        // Changing listener position sends a new spatial frame.
        val movedCam = SlData.GlobalPos.fromRegionHandle(handle, 130.0f, 64.25f, 24.0f)
        s.updateSpatial(globalPos, east, movedCam, north)
        channel.signal.awaitCondition(what = "second spatial frame") {
            channel.sent.count { it.startsWith("{\"sp\":") } > sentAfterFirst
        }
        s.leave()
        sc.cancel()
    }

    @Test fun regionCrossingAutoRejoinsSpatialVoiceAndPreservesMultiagent() = runBlocking {
        var currentParcel = parcelReplyFor(10, "sip:regionA-parcel10")
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seedA" || url == "https://sim/seedB" ->
                    ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))

                url == "https://sim/parcelvoice" -> ok(currentParcel)

                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())

                url == "https://sim/provision" -> ok(answerReply)

                url == "https://sim/signaling" -> ok(emptyMap())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(http, sc) { caps }.apply { this.engine = engine }

        // Join spatial voice in region A.
        controller.onRegionEntered("https://sim/seedA")
        controller.joinLocal()
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertEquals(1, engine.peers.size)

        // Cross into region B: old spatial peer closes, then ParcelProperties triggers auto-rejoin.
        currentParcel = parcelReplyFor(20, "sip:regionB-parcel20")
        controller.onRegionEntered("https://sim/seedB")
        assertTrue(engine.peers[0].closed)
        assertEquals(VoiceSessionState.IDLE, controller.state.value)

        controller.refreshParcelVoice()
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertEquals(2, engine.peers.size)
        assertEquals(20, controller.parcelVoice.value!!.parcelLocalId)

        // Now switch to a Multiagent call and cross regions: the Multiagent peer stays untouched!
        controller.joinMultiagent("group-chan", "group-cred")
        val multiPeer = engine.peers.last()
        assertFalse(multiPeer.closed)

        currentParcel = parcelReplyFor(30, "sip:regionC-parcel30")
        controller.onRegionEntered("https://sim/seedA")
        controller.refreshParcelVoice()
        assertFalse(multiPeer.closed)
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertEquals(3, engine.peers.size)
        controller.leave()
        sc.cancel()
    }

    @Test fun parcelChangeSwitchesChannelAndDisabledParcelPausesWhileKeepingRejoinIntent() = runBlocking {
        var currentParcel = parcelReplyFor(1, "sip:parcel-1")
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))
                url == "https://sim/parcelvoice" -> ok(currentParcel)
                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())
                url == "https://sim/provision" -> ok(answerReply)
                url == "https://sim/signaling" -> ok(emptyMap())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(http, sc) { caps }.apply { this.engine = engine }
        controller.onRegionEntered("https://sim/seed")
        controller.joinLocal()
        assertEquals(1, engine.peers.size)

        // Same channelUri is a no-op (no reconnect).
        controller.refreshParcelVoice()
        assertEquals(1, engine.peers.size)

        // Different channelUri reconnects to the new parcel channel.
        currentParcel = parcelReplyFor(2, "sip:parcel-2")
        controller.refreshParcelVoice()
        assertEquals(2, engine.peers.size)
        assertTrue(engine.peers[0].closed)
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)

        // Entering a voice-disabled parcel disconnects cleanly while preserving rejoin intent.
        currentParcel = parcelReplyFor(3, "")
        controller.refreshParcelVoice()
        assertTrue(engine.peers[1].closed)
        assertEquals(VoiceSessionState.IDLE, controller.state.value)

        // Returning to a voice-enabled parcel automatically rejoins.
        currentParcel = parcelReplyFor(4, "sip:parcel-4")
        controller.refreshParcelVoice()
        assertEquals(3, engine.peers.size)
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)

        // Explicit user leave() clears rejoin intent so subsequent parcel changes do not auto-join.
        controller.leave()
        currentParcel = parcelReplyFor(5, "sip:parcel-5")
        controller.refreshParcelVoice()
        assertEquals(3, engine.peers.size)
        assertEquals(VoiceSessionState.IDLE, controller.state.value)
        sc.cancel()
    }

    @Test fun reactiveMicrophoneMutedSyncsUserTogglesAndSelfModeratorMute() = runBlocking {
        val http = modHttp()
        val engine = FakeEngine()
        val sc = scope()
        val self = UUID(71, 72)
        val controller = VoiceController(http, sc) { modCaps }.apply {
            this.engine = engine
            this.localAgentId = self
        }
        assertFalse(controller.microphoneMuted.value)

        controller.joinLocal()
        val peer = engine.peers.single()
        peer.channel.open()

        // User mute toggle updates StateFlow and peer.
        controller.setMicrophoneMuted(true)
        assertTrue(controller.microphoneMuted.value)
        assertEquals(false, peer.micEnabled)

        controller.setMicrophoneMuted(false)
        assertFalse(controller.microphoneMuted.value)
        assertEquals(true, peer.micEnabled)

        // Inbound moderator mute sets microphoneMuted + selfModeratorMuted StateFlows to true and cuts mic.
        peer.channel.incoming("{\"$self\":{\"j\":{\"p\":true}}}")
        val _ = controller.participants.awaitState(what = "self participant") { it.containsKey(self) }
        peer.channel.incoming("{\"m\":{\"$self\":true}}")
        val _ = controller.microphoneMuted.awaitState(what = "microphoneMuted") { it }
        val _ = controller.selfModeratorMuted.awaitState(what = "selfModeratorMuted") { it }
        assertEquals(false, peer.micEnabled)

        // While moderator-muted, user unmute attempts remain muted.
        controller.setMicrophoneMuted(false)
        assertTrue(controller.microphoneMuted.value)
        assertEquals(false, peer.micEnabled)

        // Inbound moderator unmute clears selfModeratorMuted but NEVER auto-unmutes the local mic.
        peer.channel.incoming("{\"m\":{\"$self\":false}}")
        val _ = controller.selfModeratorMuted.awaitState(what = "selfModeratorMuted cleared") { !it }
        assertTrue(controller.microphoneMuted.value)
        assertEquals(false, peer.micEnabled)

        // Once moderator unmutes, explicit resident unmute succeeds.
        controller.setMicrophoneMuted(false)
        assertFalse(controller.microphoneMuted.value)
        assertEquals(true, peer.micEnabled)

        controller.leave()
        assertFalse(controller.hasMicrophoneCapture.value)
        assertFalse(controller.selfModeratorMuted.value)
        sc.cancel()
    }

    @Test fun listenOnlyJoinGuardsUnmuteAndRejoinWithCaptureEnablesMic() = runBlocking {
        val http = modHttp()
        val engine = FakeEngine()
        var captureAvailable = false
        engine.configure = { peer -> peer.micCaptureAttached = captureAvailable }
        val sc = scope()
        val controller = VoiceController(http, sc) { modCaps }.apply {
            this.engine = engine
        }

        // Joining without microphone capture forces listen-only muted state.
        controller.joinLocal()
        val listenOnlyPeer = engine.peers.single()
        assertFalse(controller.hasMicrophoneCapture.value)
        assertTrue(controller.microphoneMuted.value)
        assertEquals(false, listenOnlyPeer.micEnabled)

        // Attempting to unmute while listen-only must not flip UI state or enable the missing track.
        controller.setMicrophoneMuted(false)
        assertTrue(controller.microphoneMuted.value)
        assertEquals(false, listenOnlyPeer.micEnabled)

        // After RECORD_AUDIO is granted, leaving + unmuting + rejoining negotiates a live capture track.
        captureAvailable = true
        controller.leave()
        controller.setMicrophoneMuted(false)
        controller.joinLocal()
        val sendRecvPeer = engine.peers.last()
        assertTrue(controller.hasMicrophoneCapture.value)
        assertFalse(controller.microphoneMuted.value)
        assertEquals(true, sendRecvPeer.micEnabled)

        controller.leave()
        assertFalse(controller.hasMicrophoneCapture.value)
        sc.cancel()
    }

    @Test fun multiagentSessionsSkipSpatialFrames() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Multiagent("chan-1", "cred-1"), primary = true, availability = VoiceAvailability.WebRtc)
        val channel = engine.peers.single().channel
        channel.open()
        channel.signal.awaitCondition(what = "multiagent join frame") { channel.sent.any { it == "{\"j\":{\"p\":true}}" } }

        val pos = SlData.GlobalPos(100, 200, 300)
        val heading = SlData.Heading.IDENTITY
        s.updateSpatial(pos, heading, pos, heading)
        delay(80)
        assertTrue(channel.sent.none { it.startsWith("{\"sp\":") })
        s.leave()
        sc.cancel()
    }

    @Test fun controllerAppliesLiveVoiceProcessingUpdatesMidCall() = runBlocking {
        val http = modHttp()
        val engine = FakeEngine()
        val sc = scope()
        var currentSettings = VoiceProcessingSettings.DEFAULT
        val controller = VoiceController(http, sc) { modCaps }.apply {
            this.engine = engine
            this.voiceProcessingSettings = { currentSettings }
        }
        controller.joinLocal()
        assertEquals(listOf(VoiceProcessingSettings.DEFAULT), engine.appliedProcessing)

        val updated = VoiceProcessingSettings(
            echoCancellation = false,
            automaticGainControl = false,
            noiseSuppressionLevel = VoiceProcessingSettings.NS_NONE,
        )
        currentSettings = updated
        controller.applyVoiceProcessing(updated)
        assertEquals(listOf(VoiceProcessingSettings.DEFAULT, updated), engine.appliedProcessing)
        controller.leave()
        sc.cancel()
    }

    @Test fun multiagentSessionSkipsSpatialFrames() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Multiagent("chan-1", "cred-1"), primary = true, availability = VoiceAvailability.WebRtc)
        val channel = engine.peers.single().channel
        channel.open()
        channel.signal.awaitCondition(what = "multiagent join frame") { channel.sent.any { it == "{\"j\":{\"p\":true}}" } }

        val pos = SlData.GlobalPos(100, 200, 300)
        val heading = SlData.Heading(0, 0, 0, 100)
        s.updateSpatial(pos, heading, pos, heading)
        delay(100)
        assertTrue(channel.sent.none { it.startsWith("{\"sp\":") })
        s.leave()
        sc.cancel()
    }

    @Test fun listenOnlyGuardsUnmuteUntilMidCallRejoinAttachesMicrophone() = runBlocking {
        val http = modHttp()
        val engine = FakeEngine()
        var allowMic = false
        engine.configure = { peer -> peer.micCaptureAttached = allowMic }
        val sc = scope()
        val controller = VoiceController(http, sc) { modCaps }.apply {
            this.engine = engine
        }

        controller.joinLocal()
        val firstPeer = engine.peers.single()
        assertTrue(controller.listenOnly.value)
        assertTrue(controller.microphoneMuted.value)
        assertEquals(false, firstPeer.micEnabled)

        // Attempting to unmute in listen-only mode must remain muted.
        controller.setMicrophoneMuted(false)
        assertTrue(controller.microphoneMuted.value)
        assertEquals(false, firstPeer.micEnabled)

        // Mid-call RECORD_AUDIO grant rejoins and attaches the microphone track.
        allowMic = true
        assertTrue(controller.rejoinActiveWithMicrophone())
        assertEquals(2, engine.peers.size)
        assertTrue(firstPeer.closed)
        assertFalse(controller.listenOnly.value)
        assertFalse(controller.microphoneMuted.value)
        assertEquals(true, engine.peers[1].micEnabled)

        controller.leave()
        sc.cancel()
    }

    @Test fun selfModeratorMutedFlowTracksStateAndLeavesMicMutedOnUnmute() = runBlocking {
        val http = modHttp()
        val engine = FakeEngine()
        val sc = scope()
        val self = UUID(81, 82)
        val controller = VoiceController(http, sc) { modCaps }.apply {
            this.engine = engine
            this.localAgentId = self
        }
        assertFalse(controller.moderatorMuted.value)

        controller.joinLocal()
        val peer = engine.peers.single()
        peer.channel.open()
        peer.channel.incoming("{\"$self\":{\"j\":{\"p\":true}}}")
        val _ = controller.participants.awaitState(what = "self participant") { it.containsKey(self) }

        peer.channel.incoming("{\"m\":{\"$self\":true}}")
        val _ = controller.moderatorMuted.awaitState(what = "moderatorMuted") { it }
        val _ = controller.microphoneMuted.awaitState(what = "microphoneMuted") { it }
        assertEquals(false, peer.micEnabled)

        peer.channel.incoming("{\"m\":{\"$self\":false}}")
        val _ = controller.moderatorMuted.awaitState(what = "moderatorMuted cleared") { !it }
        // Moderator unmute clears moderatorMuted but leaves local mic muted until user action.
        assertTrue(controller.microphoneMuted.value)
        assertEquals(false, peer.micEnabled)

        // User can now explicitly unmute.
        controller.setMicrophoneMuted(false)
        assertFalse(controller.microphoneMuted.value)
        assertEquals(true, peer.micEnabled)

        controller.leave()
        assertFalse(controller.moderatorMuted.value)
        sc.cancel()
    }

    @Test fun fiveLevelVoiceApmConfigMapsAllNoiseSuppressionLevels() {
        val none = VoiceApmConfig.fromSettings(
            VoiceProcessingSettings(
                echoCancellation = true,
                automaticGainControl = true,
                noiseSuppressionLevel = VoiceProcessingSettings.NS_NONE,
            ),
        )
        assertFalse(none.noiseSuppressionEnabled)
        assertNull(none.noiseSuppressionLevel)
        assertTrue(none.echoCancellerEnabled)
        assertFalse(none.echoCancellerMobileMode)
        assertFalse(none.gainController1Enabled)
        assertTrue(none.gainController2Enabled)
        assertTrue(none.gainController2AdaptiveDigital)
        assertTrue(none.highPassFilterEnabled)
        assertTrue(none.transientSuppressionEnabled)

        val expected = listOf(
            VoiceProcessingSettings.NS_LOW to VoiceApmConfig.NoiseSuppressionLevel.LOW,
            VoiceProcessingSettings.NS_MODERATE to VoiceApmConfig.NoiseSuppressionLevel.MODERATE,
            VoiceProcessingSettings.NS_HIGH to VoiceApmConfig.NoiseSuppressionLevel.HIGH,
            VoiceProcessingSettings.NS_VERY_HIGH to VoiceApmConfig.NoiseSuppressionLevel.VERY_HIGH,
        )
        for ((settingLevel, expectedLevel) in expected) {
            val cfg = VoiceApmConfig.fromSettings(
                VoiceProcessingSettings(
                    echoCancellation = false,
                    automaticGainControl = false,
                    noiseSuppressionLevel = settingLevel,
                ),
            )
            assertFalse(cfg.echoCancellerEnabled)
            assertFalse(cfg.gainController2Enabled)
            assertTrue(cfg.noiseSuppressionEnabled)
            assertEquals(expectedLevel, cfg.noiseSuppressionLevel)
            assertEquals(VoiceApmConfig.SAMPLE_RATE_HZ, cfg.sampleRateHz)
            assertEquals(VoiceApmConfig.CHANNELS, cfg.channels)
        }
    }

    // ---- Handover ICE restart, bounded re-provision, and involuntary disconnect rejoin persistence ----

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun iceDisconnectedRestartsIceAndCancelsGraceTimerOnConnected() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sc = CoroutineScope(SupervisorJob() + dispatcher)
        val http = http()
        val engine = FakeEngine()
        val s = VoiceChannelSession(
            signaling = VoiceSignaling(http),
            caps = { caps },
            engine = engine,
            parentScope = sc,
            gridKey = { "agni" },
            trickleFlushIntervalMs = 20,
            spatialIntervalMs = 20,
            iceDisconnectGraceMs = 250,
            monotonicClock = { testScheduler.currentTime },
        )
        try {
            s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
            runCurrent()
            val peer = engine.peers.single()

            peer.iceDisconnected()
            runCurrent()
            assertEquals(1, peer.restartIceCount)

            // Advance virtual time partway through the 250 ms grace window, then reconnect ICE.
            advanceTimeBy(50)
            runCurrent()
            peer.iceConnected()
            runCurrent()

            // Advance virtual time past the 250 ms grace window — timer must have been cancelled.
            advanceTimeBy(350)
            runCurrent()
            assertEquals(VoiceSessionState.CONNECTED, s.state.value)
            assertFalse(peer.closed)
            s.leave()
            runCurrent()
        } finally {
            sc.cancel()
        }
    }

    @Test fun iceDisconnectedPastGraceWindowFallsBackToFailureTeardown() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = VoiceChannelSession(
            signaling = VoiceSignaling(http),
            caps = { caps },
            engine = engine,
            parentScope = sc,
            gridKey = { "agni" },
            trickleFlushIntervalMs = 20,
            spatialIntervalMs = 20,
            iceDisconnectGraceMs = 120,
        )
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val peer = engine.peers.single()

        peer.iceDisconnected()
        val _ = s.state.awaitState(what = "FAILED after grace window") { it == VoiceSessionState.FAILED }
        peer.signal.awaitCondition(what = "peer closed after grace window") { peer.closed }
        assertEquals(1, peer.restartIceCount)
        assertTrue(peer.closed)
        http.requestSignal.awaitCondition(what = "logout provision") {
            bodies(http, "https://sim/provision").any { it["logout"] == true }
        }
        sc.cancel()
    }

    @Test fun networkHandoverRestartsIceAndResumesTrickleFlushing() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val controller = VoiceController(http, sc, capabilities = { caps }).apply {
            this.engine = engine
            gridKey = "agni"
        }
        controller.joinLocal()
        val peer = engine.peers.single()

        // Complete initial ICE gathering so the initial trickle loop exits.
        peer.iceComplete()
        http.requestSignal.awaitCondition(what = "initial ICE completion sentinel") {
            bodies(http, "https://sim/signaling").any { it["candidate"].asLlsdMap()?.get("completed") == true }
        }

        // Network handover triggers ICE-restart offer/answer renegotiation and allows post-handover candidates to trickle.
        controller.onNetworkHandover()
        peer.signal.awaitCondition(what = "reoffer renegotiation") {
            peer.restartIceCount == 1 && peer.createOfferIceRestartCount == 1 &&
                peer.remoteSdp?.replace("\r\n", "\n") == REOFFER_ANSWER_SDP.replace("\r\n", "\n")
        }
        val reofferPost = bodies(http, "https://sim/signaling").first { it.containsKey("jsep") }
        assertEquals("vs-123", reofferPost["viewer_session"])
        assertEquals("webrtc", reofferPost["voice_server_type"])
        val reofferSdp = reofferPost["jsep"].asLlsdMap()!!["sdp"] as String
        assertTrue("ICE-restart offer must be Opus-munged", reofferSdp.contains("a=rtpmap:111 opus/48000/2"))
        assertTrue("ICE-restart offer must include SL stereo fmtp", reofferSdp.contains("stereo=1"))

        peer.iceCandidate("candidate:post-handover")
        http.requestSignal.awaitCondition(what = "post-handover candidate trickle") {
            bodies(http, "https://sim/signaling").any { body ->
                (body["candidates"] as? List<*>)?.any {
                    it.asLlsdMap()?.get("candidate") == "candidate:post-handover"
                } == true
            }
        }
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        controller.leave()
        sc.cancel()
    }

    @Test fun onNetworkHandoverStartsGraceTimerAndBoundsTrickleWithoutGatheringComplete() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val s = VoiceChannelSession(
            signaling = VoiceSignaling(http),
            caps = { caps },
            engine = engine,
            parentScope = sc,
            gridKey = { "agni" },
            trickleFlushIntervalMs = 20,
            spatialIntervalMs = 20,
            iceDisconnectGraceMs = 300,
            iceGatheringTimeoutMs = 90,
        )
        val seenEvents = s.events.recordIn(sc)

        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val peer = engine.peers.single()
        peer.iceComplete()
        http.requestSignal.awaitCondition(what = "first ICE completion sentinel") {
            bodies(http, "https://sim/signaling").any { it["candidate"].asLlsdMap()?.get("completed") == true }
        }

        // Trigger handover without ever calling peer.iceComplete() or peer.iceConnected().
        s.onNetworkHandover()
        peer.signal.awaitCondition(what = "reoffer answer applied") {
            peer.createOfferIceRestartCount == 1 &&
                peer.remoteSdp?.replace("\r\n", "\n") == REOFFER_ANSWER_SDP.replace("\r\n", "\n")
        }
        peer.iceCandidate("candidate:timeout-bound")

        // Trickle loop must flush the candidate and emit a second completion sentinel when iceGatheringTimeoutMs elapses.
        http.requestSignal.awaitCondition(what = "second ICE completion sentinel") {
            bodies(http, "https://sim/signaling").count {
                it["candidate"].asLlsdMap()?.get("completed") == true
            } >= 2
        }

        // Because ICE never reconnected before iceDisconnectGraceMs, the grace timer escalates to FAILED.
        val _ = s.state.awaitState(what = "FAILED state") { it == VoiceSessionState.FAILED }
        val _ = seenEvents.awaitState(what = "IceConnectionFailed event") { it.any { e -> e == VoiceEvent.IceConnectionFailed } }
        peer.signal.awaitCondition(what = "peer closed after grace timeout") { peer.closed }
        assertTrue(peer.closed)
        sc.cancel()
    }

    @Test fun concurrentNetworkHandoversSerializeRenegotiationWithoutOverlap() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val inFlightOffers = AtomicInteger(0)
        val overlapDetected = AtomicBoolean(false)
        val firstOfferEntered = CompletableDeferred<Unit>()
        val releaseFirstOffer = CompletableDeferred<Unit>()
        engine.configure = { peer ->
            peer.suspendOfferHook = { iceRestart ->
                if (iceRestart) {
                    if (inFlightOffers.incrementAndGet() > 1) {
                        overlapDetected.set(true)
                    }
                    try {
                        if (!firstOfferEntered.isCompleted) {
                            firstOfferEntered.complete(Unit)
                            releaseFirstOffer.await()
                        }
                        RESTART_OFFER_SDP
                    } finally {
                        inFlightOffers.decrementAndGet()
                    }
                } else {
                    OFFER_SDP
                }
            }
        }
        val sc = scope()
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val peer = engine.peers.single()

        // Fire first handover and wait until it is actively inside createOffer(iceRestart = true).
        s.onNetworkHandover()
        firstOfferEntered.await()

        // Fire multiple concurrent handovers while the first renegotiation is in flight.
        s.onNetworkHandover()
        s.onNetworkHandover()
        s.onNetworkHandover()
        delay(50)
        assertFalse("Concurrent handovers must never overlap createOffer", overlapDetected.get())

        // Release the first offer; the coalesced second renegotiation runs sequentially after it.
        releaseFirstOffer.complete(Unit)
        peer.signal.awaitCondition(what = "createOfferIceRestartCount == 2") { peer.createOfferIceRestartCount == 2 }
        assertFalse("Serialized renegotiations must never overlap", overlapDetected.get())
        assertEquals(VoiceSessionState.CONNECTED, s.state.value)
        s.leave()
        sc.cancel()
    }

    @Test fun rejectedReofferEscalatesToIceConnectionFailedAndReprovisionsWithCachedIceServers() = runBlocking {
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))
                url == "https://sim/parcelvoice" -> ok(parcelReply)
                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())
                url == "https://sim/provision" -> ok(turnAnswerReply)
                url == "https://sim/signaling" && body.contains("<key>jsep</key>") -> HttpResponse(500, ByteArray(0))
                url == "https://sim/signaling" -> ok(emptyMap())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(
            http = http,
            scope = sc,
            capabilities = { caps },
            iceDisconnectGraceMs = 1_000,
            iceRetryBaseBackoffMs = 20,
        ).apply {
            this.engine = engine
            gridKey = "agni"
        }
        val seenEvents = controller.events.recordIn(sc)

        controller.onRegionEntered("https://sim/seed")
        controller.joinLocal()
        val firstPeer = engine.peers.single()
        val remotePeerId = UUID(91, 92)
        controller.setMicrophoneMuted(true)
        controller.setPeerVolume(remotePeerId, 0.75f)
        assertTrue(controller.microphoneMuted.value)

        // Handover re-offer returns HTTP 500 -> immediate IceConnectionFailed -> automatic re-provision with cached TURN.
        controller.onNetworkHandover()
        val _ = seenEvents.awaitState(what = "IceConnectionFailed") { it.any { e -> e == VoiceEvent.IceConnectionFailed } }
        engine.signal.awaitCondition(what = "2nd peer created") { engine.peers.size == 2 }
        val _ = controller.state.awaitState(what = "CONNECTED after reprovision") { it == VoiceSessionState.CONNECTED }
        assertTrue(firstPeer.closed)
        assertEquals("turn:relay.secondlife.io:3478?transport=udp", engine.lastIceServers!!.single().urls.single())

        // Mute state and per-peer volume override survive fallback re-provision.
        val secondPeer = engine.peers[1]
        assertTrue(controller.microphoneMuted.value)
        assertEquals(false, secondPeer.micEnabled)
        assertEquals(0.75f, controller.peerVolumes.value[remotePeerId]!!, 0.001f)
        secondPeer.channel.open()
        secondPeer.channel.incoming("{\"$remotePeerId\":{\"j\":{\"p\":true}}}")
        secondPeer.channel.signal.awaitCondition(what = "gain frame") {
            secondPeer.channel.sent.any { it == SlData.gainFrame(remotePeerId, 0.75f, initialJoin = true) }
        }

        controller.leave()
        sc.cancel()
    }

    @Test fun handoverGraceTimerExpiryReprovisionsWithCachedIceServers() = runBlocking {
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))
                url == "https://sim/parcelvoice" -> ok(parcelReply)
                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())
                url == "https://sim/provision" -> ok(turnAnswerReply)
                url == "https://sim/signaling" && body.contains("<key>jsep</key>") -> ok(reofferAnswerReply)
                url == "https://sim/signaling" -> ok(emptyMap())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(
            http = http,
            scope = sc,
            capabilities = { caps },
            iceDisconnectGraceMs = 100,
            iceRetryBaseBackoffMs = 20,
        ).apply {
            this.engine = engine
            gridKey = "agni"
        }
        val seenEvents = controller.events.recordIn(sc)

        controller.onRegionEntered("https://sim/seed")
        controller.joinLocal()
        val firstPeer = engine.peers.single()

        // Handover succeeds on signaling, but ICE never reconnects before the 100 ms grace window expires.
        controller.onNetworkHandover()
        val _ = seenEvents.awaitState(what = "IceConnectionFailed") { it.any { e -> e == VoiceEvent.IceConnectionFailed } }
        engine.signal.awaitCondition(what = "2nd peer created") { engine.peers.size == 2 }
        val _ = controller.state.awaitState(what = "CONNECTED after reprovision") { it == VoiceSessionState.CONNECTED }
        assertTrue(firstPeer.closed)
        assertEquals("turn:relay.secondlife.io:3478?transport=udp", engine.lastIceServers!!.single().urls.single())

        controller.leave()
        sc.cancel()
    }

    @Test fun multiagentRegionCrossingHandoverReofferRejectionReprovisionsOnNewRegionCaps() = runBlocking {
        val capsA = mapOf(
            "ProvisionVoiceAccountRequest" to "https://sim/provisionA",
            "VoiceSignalingRequest" to "https://sim/signalingA",
            "ParcelVoiceInfoRequest" to "https://sim/parcelvoice",
        )
        val capsB = mapOf(
            "ProvisionVoiceAccountRequest" to "https://sim/provisionB",
            "VoiceSignalingRequest" to "https://sim/signalingB",
            "ParcelVoiceInfoRequest" to "https://sim/parcelvoice",
        )
        var currentCaps = capsA
        val provisionedUrls = CopyOnWriteArrayList<String>()
        val signalingUrls = CopyOnWriteArrayList<String>()
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seedA" || url == "https://sim/seedB" ->
                    ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))

                url == "https://sim/parcelvoice" -> ok(parcelReply)

                (url == "https://sim/provisionA" || url == "https://sim/provisionB") && body.contains("logout") ->
                    ok(emptyMap())

                url == "https://sim/provisionA" || url == "https://sim/provisionB" -> {
                    provisionedUrls += url
                    ok(turnAnswerReply)
                }

                url == "https://sim/signalingB" && body.contains("<key>jsep</key>") -> {
                    signalingUrls += url
                    HttpResponse(500, ByteArray(0))
                }

                url == "https://sim/signalingA" || url == "https://sim/signalingB" -> ok(emptyMap())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(
            http = http,
            scope = sc,
            capabilities = { currentCaps },
            iceDisconnectGraceMs = 1_000,
            iceRetryBaseBackoffMs = 20,
        ).apply {
            this.engine = engine
            gridKey = "agni"
        }
        val seenEvents = controller.events.recordIn(sc)

        controller.onRegionEntered("https://sim/seedA")
        controller.joinMultiagent("group-chan", "group-cred", callLabel = "Group Call")
        val firstPeer = engine.peers.single()
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertTrue(controller.voiceContinuityActive.value)
        assertEquals(listOf("https://sim/provisionA"), provisionedUrls)

        // Cross into region B with new caps: active Multiagent peer stays alive.
        currentCaps = capsB
        controller.onRegionEntered("https://sim/seedB")
        assertFalse(firstPeer.closed)
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertTrue(controller.voiceContinuityActive.value)

        // Network handover posts the old viewerSession to region B's VoiceSignalingRequest cap and gets HTTP 500.
        // Controller must still recover the Multiagent session by re-provisioning on region B's cap.
        controller.onNetworkHandover()
        val _ = seenEvents.awaitState(what = "IceConnectionFailed after crossing handover") {
            it.any { e -> e == VoiceEvent.IceConnectionFailed }
        }
        engine.signal.awaitCondition(what = "2nd peer created after crossing reprovision") { engine.peers.size == 2 }
        val _ = controller.state.awaitState(what = "CONNECTED on region B") { it == VoiceSessionState.CONNECTED }
        assertTrue(firstPeer.closed)
        assertTrue(controller.voiceContinuityActive.value)
        assertEquals("Group Call", controller.activeCallLabel.value)
        assertEquals(listOf("https://sim/signalingB"), signalingUrls)
        assertEquals(listOf("https://sim/provisionA", "https://sim/provisionB"), provisionedUrls)

        controller.leave()
        sc.cancel()
    }

    @Test fun multiagentOfflineRecoverySurvivesRegionCrossingAndClearsOnDisconnect() = runBlocking {
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seedA" || url == "https://sim/seedB" || url == "https://sim/seedC" ->
                    ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))

                url == "https://sim/parcelvoice" -> ok(parcelReply)

                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())

                url == "https://sim/provision" -> ok(turnAnswerReply)

                url == "https://sim/signaling" -> ok(emptyMap())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val online = AtomicBoolean(true)
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(
            http = http,
            scope = sc,
            capabilities = { caps },
            isOnline = { online.get() },
            iceDisconnectGraceMs = 80,
            iceRetryBaseBackoffMs = 30,
        ).apply {
            this.engine = engine
            gridKey = "agni"
        }

        controller.onRegionEntered("https://sim/seedA")
        controller.joinMultiagent("group-chan", "group-cred", callLabel = "Team Voice")
        assertEquals(1, engine.peers.size)
        assertTrue(controller.voiceContinuityActive.value)

        // 1. Offline ICE failure followed by region crossing preserves Multiagent pendingOfflineRecovery.
        online.set(false)
        engine.peers[0].iceFailed()
        val _ = controller.state.awaitState(what = "FAILED while offline") { it == VoiceSessionState.FAILED }
        assertTrue(controller.voiceContinuityActive.value)

        controller.onRegionEntered("https://sim/seedB")
        assertTrue(controller.voiceContinuityActive.value)
        assertEquals(1, engine.peers.size)

        online.set(true)
        controller.onNetworkHandover()
        engine.signal.awaitCondition(what = "peer 2 recovered after crossing") { engine.peers.size == 2 }
        val _ = controller.state.awaitState(what = "CONNECTED after crossing offline recovery") {
            it == VoiceSessionState.CONNECTED
        }
        assertTrue(controller.voiceContinuityActive.value)

        // 2. Region crossing followed by offline ICE failure still defers recovery and recovers when online.
        controller.onRegionEntered("https://sim/seedC")
        online.set(false)
        engine.peers[1].iceFailed()
        val _ = controller.state.awaitState(what = "FAILED while offline after crossing") {
            it == VoiceSessionState.FAILED
        }
        assertTrue(controller.voiceContinuityActive.value)

        online.set(true)
        controller.onNetworkHandover()
        engine.signal.awaitCondition(what = "peer 3 recovered after post-crossing offline failure") {
            engine.peers.size == 3
        }
        val _ = controller.state.awaitState(what = "CONNECTED after post-crossing offline recovery") {
            it == VoiceSessionState.CONNECTED
        }
        assertTrue(controller.voiceContinuityActive.value)

        // 3. onDisconnected clears pending Multiagent offline recovery so a later handover never rejoins.
        online.set(false)
        engine.peers[2].iceFailed()
        val _ = controller.state.awaitState(what = "FAILED before disconnect") { it == VoiceSessionState.FAILED }
        controller.onDisconnected(preserveIntent = false)
        assertFalse(controller.voiceContinuityActive.value)

        online.set(true)
        controller.onNetworkHandover()
        delay(100)
        assertEquals("Disconnected Multiagent offline recovery must not rejoin", 3, engine.peers.size)

        controller.leave()
        sc.cancel()
    }

    @Test fun multiagentRegionCrossingRetryExhaustionAndRetryJoinFailureClearContinuity() = runBlocking {
        var currentCaps = caps
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seedA" || url == "https://sim/seedB" || url == "https://sim/seedNoProvision" ->
                    ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))

                url == "https://sim/parcelvoice" -> ok(parcelReply)

                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())

                url == "https://sim/provision" -> ok(turnAnswerReply)

                url == "https://sim/signaling" -> ok(emptyMap())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(
            http = http,
            scope = sc,
            capabilities = { currentCaps },
            iceDisconnectGraceMs = 80,
            iceRetryBaseBackoffMs = 15,
        ).apply {
            this.engine = engine
            gridKey = "agni"
        }

        // 1. After a region crossing, exhausting MAX_ICE_REPROVISION_ATTEMPTS on Multiagent clears continuity.
        controller.onRegionEntered("https://sim/seedA")
        controller.joinMultiagent("group-chan", "group-cred", callLabel = "Exhaustion Call")
        assertEquals(1, engine.peers.size)
        assertTrue(controller.voiceContinuityActive.value)

        controller.onRegionEntered("https://sim/seedB")
        assertFalse(engine.peers[0].closed)

        repeat(VoiceController.MAX_ICE_REPROVISION_ATTEMPTS) {
            val idx = engine.peers.lastIndex
            engine.peers[idx].iceFailed()
            engine.signal.awaitCondition(what = "multiagent retry peer ${idx + 2}") {
                engine.peers.size == idx + 2
            }
            val _ = controller.state.awaitState(what = "CONNECTED on retry ${idx + 1}") {
                it == VoiceSessionState.CONNECTED
            }
            assertTrue(controller.voiceContinuityActive.value)
        }

        // Final failure after retries are exhausted must leave state FAILED and clear voiceContinuityActive.
        engine.peers.last().iceFailed()
        val _ = controller.state.awaitState(what = "FAILED after retry exhaustion") {
            it == VoiceSessionState.FAILED
        }
        val _ = controller.voiceContinuityActive.awaitState(
            what = "voiceContinuityActive cleared after Multiagent retry exhaustion",
        ) { !it }
        assertFalse(controller.voiceContinuityActive.value)

        // 2. Entering a region where ProvisionVoiceAccountRequest is unavailable causes the next Multiagent
        // retry join to throw inside VoiceChannelSession.join and clear voiceContinuityActive.
        controller.onRegionEntered("https://sim/seedA")
        controller.joinMultiagent("group-chan", "group-cred", callLabel = "Retry Failure Call")
        val connectedPeerIdx = engine.peers.lastIndex
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertTrue(controller.voiceContinuityActive.value)

        currentCaps = emptyMap()
        controller.onRegionEntered("https://sim/seedNoProvision")
        assertFalse(engine.peers[connectedPeerIdx].closed)

        engine.peers[connectedPeerIdx].iceFailed()
        val _ = controller.voiceContinuityActive.awaitState(
            what = "voiceContinuityActive cleared when Multiagent retry join throws",
        ) { !it }
        val _ = controller.state.awaitState(what = "FAILED after retry join throws") {
            it == VoiceSessionState.FAILED
        }
        assertFalse(controller.voiceContinuityActive.value)

        controller.leave()
        sc.cancel()
    }

    @Test fun resetForGridSwitchPreservesIntentOnSameGridAndClearsOnDifferentGrid() = runBlocking {
        val currentParcel = parcelReplyFor(15, "sip:region-parcel15")
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))
                url == "https://sim/parcelvoice" -> ok(currentParcel)
                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())
                url == "https://sim/provision" -> ok(answerReply)
                url == "https://sim/signaling" -> ok(emptyMap())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(http, sc, capabilities = { caps }).apply {
            this.engine = engine
            gridKey = "agni"
        }

        // 1. Spatial voice intent survives involuntary disconnect + same-grid resetForGridSwitch("agni").
        controller.onRegionEntered("https://sim/seed")
        controller.joinLocal()
        assertEquals(1, engine.peers.size)

        controller.onDisconnected(preserveIntent = true)
        engine.peers[0].signal.awaitCondition(what = "peer 0 closed") { engine.peers[0].closed }
        val _ = controller.state.awaitState(what = "IDLE state") { it == VoiceSessionState.IDLE }

        controller.resetForGridSwitch("agni")
        assertEquals("agni", controller.gridKey)
        controller.onRegionEntered("https://sim/seed")
        controller.refreshParcelVoice()
        assertEquals(2, engine.peers.size)
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)

        // 2. Multiagent rejoin intent also survives involuntary disconnect + same-grid resetForGridSwitch("agni").
        controller.joinMultiagent("group-chan-99", "group-cred-99", callLabel = "Builders Call")
        assertEquals(3, engine.peers.size)
        assertEquals("Builders Call", controller.activeCallLabel.value)

        controller.onDisconnected(preserveIntent = true)
        engine.peers[2].signal.awaitCondition(what = "peer 2 closed") { engine.peers[2].closed }
        val _ = controller.state.awaitState(what = "IDLE state") { it == VoiceSessionState.IDLE }

        controller.resetForGridSwitch("agni")
        assertEquals("Builders Call", controller.activeCallLabel.value)
        controller.onRegionEntered("https://sim/seed")
        assertEquals(4, engine.peers.size)
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)

        // 3. Cross-grid resetForGridSwitch("osgrid") clears rejoin intent and active call label immediately.
        controller.onDisconnected(preserveIntent = true)
        engine.peers[3].signal.awaitCondition(what = "peer 3 closed") { engine.peers[3].closed }
        val _ = controller.state.awaitState(what = "IDLE state") { it == VoiceSessionState.IDLE }

        controller.resetForGridSwitch("osgrid")
        assertEquals("osgrid", controller.gridKey)
        assertNull(controller.activeCallLabel.value)
        controller.onRegionEntered("https://sim/seed")
        controller.refreshParcelVoice()
        assertEquals(4, engine.peers.size)
        assertEquals(VoiceSessionState.IDLE, controller.state.value)

        sc.cancel()
    }

    @Test fun eventQueue404ExhaustionPreservesVoiceIntentAndCallMetadataAcrossSameGridReconnect() = runBlocking {
        val eq404Count = AtomicInteger(0)
        val allowEqOk = AtomicBoolean(false)
        val currentParcel = parcelReplyFor(77, "sip:eq404-parcel77")
        val seedCapMap = mapOf(
            "EventQueueGet" to "https://sim/eq",
            "ProvisionVoiceAccountRequest" to "https://sim/provision",
            "ParcelVoiceInfoRequest" to "https://sim/parcelvoice",
            "VoiceSignalingRequest" to "https://sim/signaling",
            "SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc"),
        )
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(seedCapMap)

                url == "https://sim/eq" -> {
                    if (allowEqOk.get()) {
                        delay(500)
                        ok(mapOf("id" to 1, "events" to emptyList<Any>()))
                    } else {
                        eq404Count.incrementAndGet()
                        HttpResponse(404, ByteArray(0))
                    }
                }

                url == "https://sim/parcelvoice" -> ok(currentParcel)

                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())

                url == "https://sim/provision" -> ok(answerReply)

                url == "https://sim/signaling" -> ok(emptyMap())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val sim = FakeSim("VoiceEq404Sim")
        val viewer = ViewerSession(
            http = http,
            scope = sc,
            eventQueueBaseBackoffMs = 5L,
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
            eventQueueMinHeldPollMs = 0L,
        )
        viewer.voice.engine = engine

        fun makeLogin(seed: String) = LoginResult(
            agentId = sim.agent.toString(),
            sessionId = UUID.randomUUID().toString(),
            secureSessionId = "",
            circuitCode = 99,
            simIp = "127.0.0.1",
            simPort = sim.socket.localPort,
            seedCapability = seed,
            firstName = "Test",
            lastName = "Resident",
            regionX = 256000,
            regionY = 256256,
            message = "",
            buddies = emptyList(),
            inventoryRootId = null,
            mfaHash = null,
            raw = emptyMap(),
        )

        try {
            // Connect with EQ temporarily healthy so we can join a multiagent call and populate metadata.
            allowEqOk.set(true)
            viewer.connect(makeLogin("https://sim/seed"), Grid.AGNI)
            val _ = viewer.capabilities.awaitState(what = "ProvisionVoiceAccountRequest cap") { it.containsKey("ProvisionVoiceAccountRequest") }
            val _ = viewer.voice.availability.awaitState(what = "WebRtc availability") { it == VoiceAvailability.WebRtc }

            // Start a multiagent call via ViewerSession's active call metadata path.
            val call = ActiveVoiceCall(
                sessionId = UUID.randomUUID(),
                label = "Squad Comms",
                channelInfo = VoiceChannelInfo("sip:squad-chan", "squad-cred"),
                isGroupCall = true,
            )
            // Populate activeMultiagentCall + activeVoiceChannelLabel by joining via reflection-free path:
            // use incoming call invite + acceptIncomingVoiceCall or join via switchToActiveCall after invite.
            viewer.voice.onIncomingCallInvite(
                IncomingVoiceCall(
                    sessionId = call.sessionId,
                    label = call.label,
                    channelInfo = call.channelInfo,
                    isGroupCall = true,
                ),
            )
            assertTrue(viewer.acceptIncomingVoiceCall())
            assertEquals("Squad Comms", viewer.activeVoiceChannelLabel.value)
            assertEquals("Squad Comms", viewer.activeMultiagentCall.value?.label)
            assertEquals(VoiceSessionState.CONNECTED, viewer.voice.state.value)
            assertEquals(1, engine.peers.size)

            // Now simulate EventQueue 404 exhaustion -> involuntary teardown(preserveVoiceIntent = true).
            allowEqOk.set(false)
            val _ = viewer.state.awaitState(timeoutMs = 10_000, what = "DISCONNECTED after EQ 404") { it == ConnectionState.DISCONNECTED }
            http.requestSignal.awaitCondition(timeoutMs = 10_000, what = "3 EQ 404s") { eq404Count.get() >= 3 }
            val _ = viewer.voice.state.awaitState(timeoutMs = 10_000, what = "voice IDLE after EQ 404") { it == VoiceSessionState.IDLE }

            // Active call metadata must be retained after involuntary EventQueue 404 teardown.
            assertEquals("Squad Comms", viewer.activeVoiceChannelLabel.value)
            assertEquals("Squad Comms", viewer.activeMultiagentCall.value?.label)
            assertEquals(Grid.AGNI.key, viewer.voice.gridKey)

            // Same-grid auto-reconnect must preserve call metadata and automatically rejoin the multiagent call!
            allowEqOk.set(true)
            viewer.connect(makeLogin("https://sim/seed"), Grid.AGNI)
            engine.signal.awaitCondition(timeoutMs = 10_000, what = "2nd peer created") { engine.peers.size == 2 }
            val _ = viewer.voice.state.awaitState(timeoutMs = 10_000, what = "voice CONNECTED") { it == VoiceSessionState.CONNECTED }
            assertEquals("Squad Comms", viewer.activeVoiceChannelLabel.value)
            assertEquals("Squad Comms", viewer.activeMultiagentCall.value?.label)

            // Explicit logout clears both metadata flows and voice intent immediately.
            viewer.logout()
            assertNull(viewer.activeVoiceChannelLabel.value)
            assertNull(viewer.activeMultiagentCall.value)
            val _ = viewer.voice.state.awaitState(what = "voice IDLE") { it == VoiceSessionState.IDLE }

            // Rejoin multiagent call, trigger involuntary EventQueue 404 teardown, then switch grids -> metadata must clear.
            allowEqOk.set(true)
            viewer.connect(makeLogin("https://sim/seed"), Grid.AGNI)
            val _ = viewer.capabilities.awaitState(what = "ProvisionVoiceAccountRequest cap") { it.containsKey("ProvisionVoiceAccountRequest") }
            val _ = viewer.voice.availability.awaitState(what = "WebRtc availability") { it == VoiceAvailability.WebRtc }
            viewer.voice.onIncomingCallInvite(
                IncomingVoiceCall(
                    sessionId = call.sessionId,
                    label = call.label,
                    channelInfo = call.channelInfo,
                    isGroupCall = true,
                ),
            )
            assertTrue(viewer.acceptIncomingVoiceCall())
            assertEquals("Squad Comms", viewer.activeVoiceChannelLabel.value)
            assertEquals("Squad Comms", viewer.activeMultiagentCall.value?.label)

            allowEqOk.set(false)
            val eqBeforeSecond404 = eq404Count.get()
            val _ = viewer.state.awaitState(timeoutMs = 10_000, what = "DISCONNECTED after 2nd EQ 404") { it == ConnectionState.DISCONNECTED }
            http.requestSignal.awaitCondition(timeoutMs = 10_000, what = "3 more EQ 404s") { eq404Count.get() >= eqBeforeSecond404 + 3 }
            assertEquals("Squad Comms", viewer.activeVoiceChannelLabel.value)
            assertEquals("Squad Comms", viewer.activeMultiagentCall.value?.label)

            viewer.setActiveGrid(Grid.OSGRID)
            assertNull(viewer.activeVoiceChannelLabel.value)
            assertNull(viewer.activeMultiagentCall.value)
            assertEquals(Grid.OSGRID.key, viewer.voice.gridKey)
        } finally {
            sim.close()
            sc.cancel()
        }
    }

    @Test fun boundedIceReprovisionRetriesUpToThreeTimesAndStopsWhenOffline() = runBlocking {
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))
                url == "https://sim/parcelvoice" -> ok(parcelReply)
                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())
                url == "https://sim/provision" -> ok(turnAnswerReply)
                url == "https://sim/signaling" -> ok(emptyMap())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val online = AtomicBoolean(true)
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(
            http = http,
            scope = sc,
            capabilities = { caps },
            isOnline = { online.get() },
            iceDisconnectGraceMs = 80,
            iceRetryBaseBackoffMs = 30,
        ).apply {
            this.engine = engine
            gridKey = "agni"
        }
        controller.onRegionEntered("https://sim/seed")
        controller.joinLocal()
        assertEquals(1, engine.peers.size)

        // 3 consecutive ICE failures trigger 3 bounded re-provision attempts (total 4 peers).
        for (attempt in 0 until VoiceController.MAX_ICE_REPROVISION_ATTEMPTS) {
            engine.peers[attempt].iceFailed()
            val expectedPeers = attempt + 2
            engine.signal.awaitCondition(what = "peer $expectedPeers created") { engine.peers.size == expectedPeers }
            val _ = controller.state.awaitState(what = "CONNECTED after retry") { it == VoiceSessionState.CONNECTED }
        }
        assertEquals(4, engine.peers.size)

        // A 4th consecutive failure exhausts the budget and stops retrying.
        engine.peers[3].iceFailed()
        val _ = controller.state.awaitState(what = "FAILED after budget exhausted") { it == VoiceSessionState.FAILED }
        delay(200)
        assertEquals(4, engine.peers.size)

        // When offline, ICE failure does not trigger any re-provision retry.
        controller.joinLocal()
        val offlinePeerIdx = engine.peers.lastIndex
        online.set(false)
        engine.peers[offlinePeerIdx].iceFailed()
        val _ = controller.state.awaitState(what = "FAILED when offline") { it == VoiceSessionState.FAILED }
        delay(150)
        assertEquals(offlinePeerIdx + 1, engine.peers.size)
        controller.leave()
        sc.cancel()
    }

    @Test fun involuntaryDisconnectPreservesSpatialAndMultiagentRejoinIntentWhileExplicitClearsIt() = runBlocking {
        val currentParcel = parcelReplyFor(15, "sip:region-parcel15")
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))
                url == "https://sim/parcelvoice" -> ok(currentParcel)
                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())
                url == "https://sim/provision" -> ok(answerReply)
                url == "https://sim/signaling" -> ok(emptyMap())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(http, sc, capabilities = { caps }).apply {
            this.engine = engine
            gridKey = "agni"
        }

        // 1. Spatial voice survives involuntary disconnect and auto-rejoins after reconnect.
        controller.onRegionEntered("https://sim/seed")
        controller.joinLocal()
        assertEquals(1, engine.peers.size)
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)

        controller.onDisconnected(preserveIntent = true)
        engine.peers[0].signal.awaitCondition(what = "peer 0 closed") { engine.peers[0].closed }
        val _ = controller.state.awaitState(what = "IDLE state") { it == VoiceSessionState.IDLE }

        controller.onRegionEntered("https://sim/seed")
        controller.refreshParcelVoice()
        assertEquals(2, engine.peers.size)
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)

        // 2. Multiagent voice survives involuntary disconnect and auto-rejoins on region entry.
        controller.joinMultiagent("group-chan-42", "group-cred-42")
        assertEquals(3, engine.peers.size)
        controller.onDisconnected(preserveIntent = true)
        engine.peers[2].signal.awaitCondition(what = "peer 2 closed") { engine.peers[2].closed }
        val _ = controller.state.awaitState(what = "IDLE state") { it == VoiceSessionState.IDLE }

        controller.onRegionEntered("https://sim/seed")
        assertEquals(4, engine.peers.size)
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        val lastProvision = bodies(http, "https://sim/provision").last { it["logout"] != true }
        assertEquals("multiagent", lastProvision["channel_type"])
        assertEquals("group-chan-42", lastProvision["channel"])
        assertEquals("group-cred-42", lastProvision["credentials"])

        // 3. Explicit disconnect (logout) clears rejoin intent and leaves voice IDLE after next login.
        controller.onDisconnected(preserveIntent = false)
        engine.peers[3].signal.awaitCondition(what = "peer 3 closed") { engine.peers[3].closed }
        val _ = controller.state.awaitState(what = "IDLE state") { it == VoiceSessionState.IDLE }

        controller.onRegionEntered("https://sim/seed")
        controller.refreshParcelVoice()
        assertEquals(4, engine.peers.size)
        assertEquals(VoiceSessionState.IDLE, controller.state.value)

        // 4. Explicit leave() also clears rejoin intent.
        controller.joinLocal()
        assertEquals(5, engine.peers.size)
        controller.leave()
        controller.onDisconnected(preserveIntent = true)
        controller.onRegionEntered("https://sim/seed")
        controller.refreshParcelVoice()
        assertEquals(5, engine.peers.size)
        assertEquals(VoiceSessionState.IDLE, controller.state.value)
        sc.cancel()
    }

    @Test fun voiceContinuityActiveStaysTrueAcrossTransitionsAndClearsOnLeaveDisabledParcelAndExhaustion() = runBlocking {
        var currentParcel = parcelReplyFor(15, "sip:region-a-parcel15")
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))
                url == "https://sim/parcelvoice" -> ok(currentParcel)
                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())
                url == "https://sim/provision" -> ok(turnAnswerReply)
                url == "https://sim/signaling" -> ok(emptyMap())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(
            http = http,
            scope = sc,
            capabilities = { caps },
            iceDisconnectGraceMs = 80,
            iceRetryBaseBackoffMs = 20,
        ).apply {
            this.engine = engine
            gridKey = "agni"
        }

        // Entering a region before joining voice keeps continuity false.
        assertFalse(controller.voiceContinuityActive.value)
        controller.onRegionEntered("https://sim/seed")
        assertFalse(controller.voiceContinuityActive.value)

        // Joining sets voiceContinuityActive to true.
        controller.joinLocal()
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertTrue(controller.voiceContinuityActive.value)

        // Track continuity transitions while crossing regions, switching parcels, and retrying ICE.
        val continuityValues = CopyOnWriteArrayList<Boolean>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            controller.voiceContinuityActive.collect { continuityValues += it }
        }

        // 1. Region crossing tears down old spatial session (transient IDLE) but preserves continuity.
        controller.onRegionEntered("https://sim/seed")
        assertEquals(VoiceSessionState.IDLE, controller.state.value)
        assertTrue("voiceContinuityActive must stay true during region crossing", controller.voiceContinuityActive.value)

        // 2. Parcel channel switch in new region rejoins without dropping continuity.
        currentParcel = parcelReplyFor(22, "sip:region-b-parcel22")
        controller.refreshParcelVoice()
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertTrue(controller.voiceContinuityActive.value)

        // 3. Switching to a different enabled parcel in the same region preserves continuity.
        currentParcel = parcelReplyFor(23, "sip:region-b-parcel23")
        controller.refreshParcelVoice()
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertTrue(controller.voiceContinuityActive.value)

        // 4. ICE reprovision retries keep continuity true across transient FAILED/IDLE/CONNECTING.
        val peerBeforeRetry = engine.peers.lastIndex
        engine.peers[peerBeforeRetry].iceFailed()
        engine.signal.awaitCondition(what = "reprovisioned peer after ICE failure") { engine.peers.size == peerBeforeRetry + 2 }
        val _ = controller.state.awaitState(what = "CONNECTED after ICE retry") { it == VoiceSessionState.CONNECTED }
        assertTrue("voiceContinuityActive must never dip to false during region/parcel/ICE transitions", continuityValues.all { it })
        collector.cancel()

        // 5. Moving onto a voice-disabled parcel clears continuity immediately.
        currentParcel = parcelReplyFor(24, "")
        controller.refreshParcelVoice()
        assertEquals(VoiceSessionState.IDLE, controller.state.value)
        assertFalse("voiceContinuityActive must clear when parcel voice is disabled", controller.voiceContinuityActive.value)

        // 6. Explicit leave() clears continuity immediately.
        currentParcel = parcelReplyFor(25, "sip:region-b-parcel25")
        controller.refreshParcelVoice()
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertTrue(controller.voiceContinuityActive.value)
        controller.leave()
        assertFalse("voiceContinuityActive must clear immediately on leave()", controller.voiceContinuityActive.value)

        // 7. Exhausting MAX_ICE_REPROVISION_ATTEMPTS clears continuity.
        controller.joinLocal()
        assertTrue(controller.voiceContinuityActive.value)
        repeat(VoiceController.MAX_ICE_REPROVISION_ATTEMPTS) {
            val idx = engine.peers.lastIndex
            engine.peers[idx].iceFailed()
            engine.signal.awaitCondition(what = "reprovisioned peer $idx") { engine.peers.size == idx + 2 }
            val _ = controller.state.awaitState(what = "CONNECTED after ICE retry $idx") { it == VoiceSessionState.CONNECTED }
            assertTrue(controller.voiceContinuityActive.value)
        }
        engine.peers.last().iceFailed()
        val _ = controller.state.awaitState(what = "FAILED after exhausting ICE retries") { it == VoiceSessionState.FAILED }
        val _ = controller.voiceContinuityActive.awaitState(what = "continuity cleared after exhausting ICE retries") { !it }
        assertFalse("voiceContinuityActive must clear after exhausting ICE retries", controller.voiceContinuityActive.value)

        // 8. Explicit disconnect (preserveIntent = false) clears continuity immediately.
        controller.joinLocal()
        assertTrue(controller.voiceContinuityActive.value)
        controller.onDisconnected(preserveIntent = false)
        assertFalse(controller.voiceContinuityActive.value)

        sc.cancel()
    }

    @Test fun offlineIceFailureDefersRecoveryUntilOnlineNetworkHandoverAndClearsOnRegionSwitchOrLeave() = runBlocking {
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))
                url == "https://sim/parcelvoice" -> ok(parcelReply)
                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())
                url == "https://sim/provision" -> ok(turnAnswerReply)
                url == "https://sim/signaling" -> ok(emptyMap())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val online = AtomicBoolean(true)
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(
            http = http,
            scope = sc,
            capabilities = { caps },
            isOnline = { online.get() },
            iceDisconnectGraceMs = 80,
            iceRetryBaseBackoffMs = 60,
        ).apply {
            this.engine = engine
            gridKey = "agni"
        }

        controller.onRegionEntered("https://sim/seed")
        controller.joinLocal()
        assertEquals(1, engine.peers.size)
        assertTrue(controller.voiceContinuityActive.value)

        // 1. IceConnectionFailed while offline: no retry scheduled, continuity stays true.
        online.set(false)
        engine.peers[0].iceFailed()
        val _ = controller.state.awaitState(what = "FAILED while offline") { it == VoiceSessionState.FAILED }
        delay(120)
        assertEquals("Offline ICE failure must not spin retries", 1, engine.peers.size)
        assertTrue("voiceContinuityActive must stay true while offline handover recovery is pending", controller.voiceContinuityActive.value)

        // Calling onNetworkHandover() while still offline must do nothing.
        controller.onNetworkHandover()
        delay(80)
        assertEquals(1, engine.peers.size)

        // Coming back online and calling onNetworkHandover() reprovisions the channel to CONNECTED.
        online.set(true)
        controller.onNetworkHandover()
        engine.signal.awaitCondition(what = "peer 2 after online handover") { engine.peers.size == 2 }
        val _ = controller.state.awaitState(what = "CONNECTED after online handover") { it == VoiceSessionState.CONNECTED }
        assertTrue(controller.voiceContinuityActive.value)

        // 2. iceRetryJob waking up offline defers recovery instead of dropping the call.
        engine.peers[1].iceFailed()
        // Drop offline during the 60ms retry backoff before iceRetryJob wakes up.
        delay(15)
        online.set(false)
        delay(120)
        assertEquals("Retry job waking up offline must not launch joinInternal", 2, engine.peers.size)
        assertTrue(controller.voiceContinuityActive.value)

        online.set(true)
        controller.onNetworkHandover()
        engine.signal.awaitCondition(what = "peer 3 after online handover") { engine.peers.size == 3 }
        val _ = controller.state.awaitState(what = "CONNECTED after deferred retry handover") { it == VoiceSessionState.CONNECTED }

        // 3. Explicit leave() clears pending offline recovery so returning online never rejoins.
        online.set(false)
        engine.peers[2].iceFailed()
        val _ = controller.state.awaitState(what = "FAILED before leave") { it == VoiceSessionState.FAILED }
        controller.leave()
        assertFalse(controller.voiceContinuityActive.value)
        online.set(true)
        controller.onNetworkHandover()
        delay(100)
        assertEquals("Pending offline recovery must be cleared by leave()", 3, engine.peers.size)

        // 4. Region switch clears stale pending offline recovery.
        controller.joinLocal()
        assertEquals(4, engine.peers.size)
        online.set(false)
        engine.peers[3].iceFailed()
        val _ = controller.state.awaitState(what = "FAILED before region switch") { it == VoiceSessionState.FAILED }
        controller.onRegionEntered("https://sim/seed")
        online.set(true)
        controller.onNetworkHandover()
        delay(100)
        assertEquals("Stale pending offline recovery must not rejoin after region switch", 4, engine.peers.size)

        controller.leave()
        sc.cancel()
    }

    @Test fun slowReofferResetsPostReofferIceDisconnectGraceTimerAfterSetRemoteDescription() = runBlocking {
        val reofferDelayMs = 200L
        val graceMs = 300L
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))

                url == "https://sim/parcelvoice" -> ok(parcelReply)

                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())

                url == "https://sim/provision" -> ok(answerReply)

                url == "https://sim/signaling" && body.contains("<key>jsep</key>") -> {
                    delay(reofferDelayMs)
                    ok(reofferAnswerReply)
                }

                url == "https://sim/signaling" -> ok(emptyMap())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val engine = FakeEngine()
        val sc = scope()
        val s = VoiceChannelSession(
            signaling = VoiceSignaling(http),
            caps = { caps },
            engine = engine,
            parentScope = sc,
            gridKey = { "agni" },
            trickleFlushIntervalMs = 20,
            spatialIntervalMs = 20,
            iceDisconnectGraceMs = graceMs,
            iceGatheringTimeoutMs = 500,
        )

        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val peer = engine.peers.single()
        peer.iceConnected()

        // Trigger handover where signaling.reoffer takes 200 ms of the 300 ms grace window.
        s.onNetworkHandover()
        peer.signal.awaitCondition(what = "reoffer remoteSdp") {
            peer.remoteSdp?.replace("\r\n", "\n") == REOFFER_ANSWER_SDP.replace("\r\n", "\n")
        }

        // Wait 180 ms after setRemoteDescription (~380 ms since onNetworkHandover > 300 ms).
        // Without resetting the grace timer post-reoffer, the session would already have FAILED.
        delay(180)
        assertEquals(
            "Post-reoffer ICE checks must receive the full grace window after setRemoteDescription",
            VoiceSessionState.CONNECTED,
            s.state.value,
        )

        // ICE connects within the fresh post-reoffer grace window -> session stays CONNECTED.
        peer.iceConnected()
        delay(250)
        assertEquals(VoiceSessionState.CONNECTED, s.state.value)

        s.leave()
        sc.cancel()
    }

    @Test fun leaveCancelsBackgroundCoroutinesBeforeClosingPeer() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val events = CopyOnWriteArrayList<String>()
        val restartStarted = CompletableDeferred<Unit>()
        val restartGate = CompletableDeferred<String>()
        engine.configure = { peer ->
            peer.suspendOfferHook = { iceRestart ->
                if (!iceRestart) {
                    OFFER_SDP
                } else {
                    restartStarted.complete(Unit)
                    try {
                        restartGate.await()
                    } finally {
                        events += "restartOfferCancelled"
                    }
                }
            }
            peer.channel.onClose = { events += "channelClosed" }
            peer.onClose = { events += "peerClosed" }
        }
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val peer = engine.peers.single()
        peer.channel.open()
        peer.channel.signal.awaitCondition(what = "SLData initial join payload") {
            peer.channel.sent.any { it == "{\"j\":{\"p\":true}}" }
        }

        // Start a background ICE restart coroutine and wait until it is suspended in createOffer().
        s.onNetworkHandover()
        restartStarted.await()

        s.leave()
        assertEquals(VoiceSessionState.CLOSED, s.state.value)
        assertTrue(peer.channel.closed)
        assertTrue(peer.closed)

        val cancelledIdx = events.indexOf("restartOfferCancelled")
        val channelClosedIdx = events.indexOf("channelClosed")
        val peerClosedIdx = events.indexOf("peerClosed")
        assertTrue("Expected restartOfferCancelled before channelClosed, events=$events", cancelledIdx in 0 until channelClosedIdx)
        assertTrue("Expected channelClosed before peerClosed, events=$events", channelClosedIdx < peerClosedIdx)
        sc.cancel()
    }

    @Test fun iceFailureCancelsBackgroundCoroutinesBeforeClosingPeer() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val events = CopyOnWriteArrayList<String>()
        val restartStarted = CompletableDeferred<Unit>()
        val restartGate = CompletableDeferred<String>()
        engine.configure = { peer ->
            peer.suspendOfferHook = { iceRestart ->
                if (!iceRestart) {
                    OFFER_SDP
                } else {
                    restartStarted.complete(Unit)
                    try {
                        restartGate.await()
                    } finally {
                        events += "restartOfferCancelled"
                    }
                }
            }
            peer.channel.onClose = { events += "channelClosed" }
            peer.onClose = { events += "peerClosed" }
        }
        val s = session(http, engine, sc)
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val peer = engine.peers.single()
        peer.channel.open()

        // Start an in-flight ICE restart coroutine, then trigger ICE failure from the engine callback.
        s.onNetworkHandover()
        restartStarted.await()
        peer.iceFailed()

        peer.signal.awaitCondition(what = "peer closed after ICE failure") { peer.closed }
        val _ = s.state.awaitState(what = "FAILED after ICE failure") { it == VoiceSessionState.FAILED }
        http.requestSignal.awaitCondition(what = "provision logout request") {
            bodies(http, "https://sim/provision").any { it["logout"] == true }
        }

        val cancelledIdx = events.indexOf("restartOfferCancelled")
        val channelClosedIdx = events.indexOf("channelClosed")
        val peerClosedIdx = events.indexOf("peerClosed")
        assertTrue("Expected restartOfferCancelled before channelClosed, events=$events", cancelledIdx in 0 until channelClosedIdx)
        assertTrue("Expected channelClosed before peerClosed, events=$events", channelClosedIdx < peerClosedIdx)
        sc.cancel()
    }

    @Test fun iceDisconnectGraceTimeoutCompletesTeardownInsideNonCancellable() = runBlocking {
        val http = http()
        val engine = FakeEngine()
        val sc = scope()
        val restartGate = CompletableDeferred<String>()
        engine.configure = { peer ->
            peer.suspendOfferHook = { iceRestart ->
                if (!iceRestart) OFFER_SDP else restartGate.await()
            }
        }
        val s = VoiceChannelSession(
            signaling = VoiceSignaling(http),
            caps = { caps },
            engine = engine,
            parentScope = sc,
            gridKey = { "agni" },
            trickleFlushIntervalMs = 20,
            spatialIntervalMs = 20,
            iceDisconnectGraceMs = 40,
        )
        s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val peer = engine.peers.single()

        // Disconnect starts the grace timer; when the grace timer itself calls handleIceFailure(),
        // NonCancellable must keep logout and closePeer() alive after cancelling sibling coroutines.
        peer.iceDisconnected()
        peer.signal.awaitCondition(what = "peer closed after grace timeout") { peer.closed }
        val _ = s.state.awaitState(what = "FAILED after grace timeout") { it == VoiceSessionState.FAILED }
        val logouts = bodies(http, "https://sim/provision").filter { it["logout"] == true }
        assertEquals(1, logouts.size)
        assertTrue(peer.channel.closed)
        assertTrue(peer.closed)
        sc.cancel()
    }

    @Test fun concurrentControlsDuringLeaveAndIceFailureAreSafe() = runBlocking {
        val target = UUID(71, 72)

        // 1. Concurrent controls during leave() with a channel that throws after close().
        run {
            val http = http()
            val engine = FakeEngine()
            val sc = scope()
            val s = session(http, engine, sc)
            s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
            val peer = engine.peers.single()
            peer.channel.throwAfterClose = true
            peer.channel.open()

            val stopHammer = AtomicBoolean(false)
            val errors = CopyOnWriteArrayList<Throwable>()
            val hammer = launch(Dispatchers.Default) {
                var toggle = false
                while (!stopHammer.get()) {
                    try {
                        toggle = !toggle
                        s.setPeerMuted(target, toggle)
                        s.setPeerVolume(target, if (toggle) 0.5f else 0.8f, initialJoin = false)
                        s.setPrimary(toggle)
                        s.setMicrophoneEnabled(toggle)
                    } catch (t: Throwable) {
                        errors += t
                    }
                }
            }
            delay(15)
            s.leave()
            delay(15)
            stopHammer.set(true)
            hammer.join()

            // Calls after teardown must also remain safe.
            s.setPeerMuted(target, true)
            s.setPeerVolume(target, 0.25f, initialJoin = false)
            s.setPrimary(false)

            assertTrue("Unexpected errors during leave(): $errors", errors.isEmpty())
            assertEquals(VoiceSessionState.CLOSED, s.state.value)
            assertTrue(peer.closed)
            sc.cancel()
        }

        // 2. Concurrent controls during handleIceFailure() with a channel that throws after close().
        run {
            val http = http()
            val engine = FakeEngine()
            val sc = scope()
            val s = session(http, engine, sc)
            s.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
            val peer = engine.peers.single()
            peer.channel.throwAfterClose = true
            peer.channel.open()

            val stopHammer = AtomicBoolean(false)
            val errors = CopyOnWriteArrayList<Throwable>()
            val hammer = launch(Dispatchers.Default) {
                var toggle = false
                while (!stopHammer.get()) {
                    try {
                        toggle = !toggle
                        s.setPeerMuted(target, toggle)
                        s.setPeerVolume(target, if (toggle) 0.3f else 0.9f, initialJoin = false)
                        s.setPrimary(toggle)
                    } catch (t: Throwable) {
                        errors += t
                    }
                }
            }
            delay(15)
            peer.iceFailed()
            peer.signal.awaitCondition(what = "peer closed during concurrent controls") { peer.closed }
            val _ = s.state.awaitState(what = "FAILED during concurrent controls") { it == VoiceSessionState.FAILED }
            delay(15)
            stopHammer.set(true)
            hammer.join()

            assertTrue("Unexpected errors during handleIceFailure(): $errors", errors.isEmpty())
            assertEquals(VoiceSessionState.FAILED, s.state.value)
            assertTrue(peer.closed)
            sc.cancel()
        }
    }

    @Test fun transientProvisioningFailuresDuringIceRetryKeepContinuityAndReconnect() = runBlocking {
        val provisionAttempt = AtomicInteger(0)
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))

                url == "https://sim/parcelvoice" -> ok(parcelReply)

                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())

                url == "https://sim/provision" -> when (provisionAttempt.incrementAndGet()) {
                    1 -> ok(turnAnswerReply)
                    2 -> HttpResponse(500, ByteArray(0))
                    3 -> throw SocketTimeoutException("read timed out")
                    else -> ok(turnAnswerReply)
                }

                url == "https://sim/signaling" -> ok(emptyMap())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(
            http = http,
            scope = sc,
            capabilities = { caps },
            iceDisconnectGraceMs = 80,
            iceRetryBaseBackoffMs = 15,
        ).apply {
            this.engine = engine
            gridKey = "agni"
        }

        controller.onRegionEntered("https://sim/seed")
        controller.joinLocal()
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertTrue(controller.voiceContinuityActive.value)

        val continuityValues = CopyOnWriteArrayList<Boolean>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            controller.voiceContinuityActive.collect { continuityValues += it }
        }

        engine.peers[0].iceFailed()
        engine.signal.awaitCondition(what = "4th peer created after transient 500 and timeout") {
            engine.peers.size == 4
        }
        val _ = controller.state.awaitState(what = "CONNECTED after transient retries") {
            it == VoiceSessionState.CONNECTED
        }
        assertEquals(4, provisionAttempt.get())
        assertTrue(
            "voiceContinuityActive must stay true across transient ICE retry join failures",
            continuityValues.all { it },
        )
        assertTrue(controller.voiceContinuityActive.value)

        collector.cancel()
        controller.leave()
        sc.cancel()
    }

    @Test fun transientProvisioningExhaustionDuringIceRetrySetsFailedAndClearsContinuity() = runBlocking {
        val provisionAttempt = AtomicInteger(0)
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))

                url == "https://sim/parcelvoice" -> ok(parcelReply)

                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())

                url == "https://sim/provision" -> {
                    if (provisionAttempt.incrementAndGet() == 1) {
                        ok(turnAnswerReply)
                    } else {
                        HttpResponse(503, ByteArray(0))
                    }
                }

                url == "https://sim/signaling" -> ok(emptyMap())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(
            http = http,
            scope = sc,
            capabilities = { caps },
            iceDisconnectGraceMs = 80,
            iceRetryBaseBackoffMs = 15,
        ).apply {
            this.engine = engine
            gridKey = "agni"
        }

        controller.onRegionEntered("https://sim/seed")
        controller.joinLocal()
        assertTrue(controller.voiceContinuityActive.value)

        engine.peers[0].iceFailed()
        val _ = controller.voiceContinuityActive.awaitState(
            what = "continuity cleared after exhausting transient join retries",
        ) { !it }
        val _ = controller.state.awaitState(what = "FAILED after transient retry exhaustion") {
            it == VoiceSessionState.FAILED
        }
        assertEquals(1 + VoiceController.MAX_ICE_REPROVISION_ATTEMPTS, provisionAttempt.get())
        delay(80)
        assertEquals(
            "No retries should run after MAX_ICE_REPROVISION_ATTEMPTS is exhausted",
            1 + VoiceController.MAX_ICE_REPROVISION_ATTEMPTS,
            provisionAttempt.get(),
        )
        assertFalse(controller.voiceContinuityActive.value)

        controller.leave()
        sc.cancel()
    }

    @Test fun transientProvisioningFailureDuringNetworkHandoverRecoveryRetriesAndReconnects() = runBlocking {
        val provisionAttempt = AtomicInteger(0)
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))

                url == "https://sim/parcelvoice" -> ok(parcelReply)

                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())

                url == "https://sim/provision" -> when (provisionAttempt.incrementAndGet()) {
                    1 -> ok(turnAnswerReply)
                    2 -> HttpResponse(500, ByteArray(0))
                    3 -> HttpResponse(429, ByteArray(0))
                    else -> ok(turnAnswerReply)
                }

                url == "https://sim/signaling" -> ok(emptyMap())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val online = AtomicBoolean(true)
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(
            http = http,
            scope = sc,
            capabilities = { caps },
            isOnline = { online.get() },
            iceDisconnectGraceMs = 80,
            iceRetryBaseBackoffMs = 15,
        ).apply {
            this.engine = engine
            gridKey = "agni"
        }

        controller.onRegionEntered("https://sim/seed")
        controller.joinLocal()
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)

        val continuityValues = CopyOnWriteArrayList<Boolean>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            controller.voiceContinuityActive.collect { continuityValues += it }
        }

        // Lose connectivity -> ICE fails -> recovery parked offline with continuity true.
        online.set(false)
        engine.peers[0].iceFailed()
        val _ = controller.state.awaitState(what = "FAILED while offline") { it == VoiceSessionState.FAILED }
        assertTrue(controller.voiceContinuityActive.value)

        // Regain connectivity -> handover recovery hits 500, then 429, then succeeds on 3rd attempt.
        online.set(true)
        controller.onNetworkHandover()
        engine.signal.awaitCondition(what = "4th peer created after handover transient retries") {
            engine.peers.size == 4
        }
        val _ = controller.state.awaitState(what = "CONNECTED after handover retries") {
            it == VoiceSessionState.CONNECTED
        }
        assertEquals(4, provisionAttempt.get())
        assertTrue(
            "voiceContinuityActive must never dip to false during handover transient retries",
            continuityValues.all { it },
        )
        assertTrue(controller.voiceContinuityActive.value)

        collector.cancel()
        controller.leave()
        sc.cancel()
    }

    @Test fun offlineMidJoinFailureParksOfflineRecoveryAndRecoversOnNextHandover() = runBlocking {
        val online = AtomicBoolean(true)
        val provisionAttempt = AtomicInteger(0)
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))

                url == "https://sim/parcelvoice" -> ok(parcelReply)

                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())

                url == "https://sim/provision" -> when (provisionAttempt.incrementAndGet()) {
                    1 -> ok(turnAnswerReply)

                    2 -> {
                        // Connectivity drops mid-provision and the socket fails.
                        online.set(false)
                        throw IOException("Network is unreachable")
                    }

                    else -> ok(turnAnswerReply)
                }

                url == "https://sim/signaling" -> ok(emptyMap())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(
            http = http,
            scope = sc,
            capabilities = { caps },
            isOnline = { online.get() },
            iceDisconnectGraceMs = 80,
            iceRetryBaseBackoffMs = 15,
        ).apply {
            this.engine = engine
            gridKey = "agni"
        }

        controller.onRegionEntered("https://sim/seed")
        controller.joinLocal()
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)

        val continuityValues = CopyOnWriteArrayList<Boolean>()
        val collector = launch(start = CoroutineStart.UNDISPATCHED) {
            controller.voiceContinuityActive.collect { continuityValues += it }
        }

        engine.peers[0].iceFailed()
        engine.signal.awaitCondition(what = "retry peer created before mid-join offline failure") {
            engine.peers.size == 2
        }
        val _ = controller.state.awaitState(what = "FAILED after mid-join offline IOException") {
            it == VoiceSessionState.FAILED
        }
        // Stay offline past backoff window: must not spin retries and must keep continuity true.
        delay(100)
        assertEquals(2, provisionAttempt.get())
        assertTrue(controller.voiceContinuityActive.value)
        assertTrue("voiceContinuityActive must stay true while parked offline", continuityValues.all { it })

        // Network returns: onNetworkHandover() resumes the parked offline recovery and reconnects.
        online.set(true)
        controller.onNetworkHandover()
        engine.signal.awaitCondition(what = "3rd peer created after online handover") {
            engine.peers.size == 3
        }
        val _ = controller.state.awaitState(what = "CONNECTED after resuming parked offline recovery") {
            it == VoiceSessionState.CONNECTED
        }
        assertEquals(3, provisionAttempt.get())
        assertTrue(controller.voiceContinuityActive.value)

        collector.cancel()
        controller.leave()
        sc.cancel()
    }

    @Test fun permanentJoinFailuresDuringRecoveryClearContinuityImmediatelyWithoutRetrying() = runBlocking {
        val provisionAttempt = AtomicInteger(0)
        var currentParcel: Map<String, Any?> = parcelReply
        var nextProvisionStatus = 200
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))

                url == "https://sim/parcelvoice" -> ok(currentParcel)

                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())

                url == "https://sim/provision" -> {
                    provisionAttempt.incrementAndGet()
                    if (nextProvisionStatus == 200) ok(turnAnswerReply) else HttpResponse(nextProvisionStatus, ByteArray(0))
                }

                url == "https://sim/signaling" -> ok(emptyMap())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(
            http = http,
            scope = sc,
            capabilities = { caps },
            iceDisconnectGraceMs = 80,
            iceRetryBaseBackoffMs = 15,
        ).apply {
            this.engine = engine
            gridKey = "agni"
        }

        // 1. HTTP 403 permanent client refusal on ICE retry clears continuity immediately with 1 attempt.
        controller.onRegionEntered("https://sim/seed")
        controller.joinLocal()
        assertEquals(1, provisionAttempt.get())
        assertTrue(controller.voiceContinuityActive.value)

        nextProvisionStatus = 403
        engine.peers.last().iceFailed()
        val _ = controller.voiceContinuityActive.awaitState(
            what = "continuity cleared immediately on HTTP 403",
        ) { !it }
        val _ = controller.state.awaitState(what = "FAILED on HTTP 403") { it == VoiceSessionState.FAILED }
        delay(80)
        assertEquals("Permanent HTTP 403 must not schedule further retries", 2, provisionAttempt.get())
        assertFalse(controller.voiceContinuityActive.value)

        // 2. Disabled parcel on ICE retry clears continuity immediately without calling provision.
        nextProvisionStatus = 200
        controller.joinLocal()
        assertEquals(3, provisionAttempt.get())
        assertTrue(controller.voiceContinuityActive.value)

        currentParcel = parcelReplyFor(15, "")
        engine.peers.last().iceFailed()
        val _ = controller.voiceContinuityActive.awaitState(
            what = "continuity cleared immediately on disabled parcel",
        ) { !it }
        val _ = controller.state.awaitState(what = "FAILED on disabled parcel") { it == VoiceSessionState.FAILED }
        delay(80)
        assertEquals("Disabled parcel must not call provision or retry", 3, provisionAttempt.get())
        assertFalse(controller.voiceContinuityActive.value)

        controller.leave()
        sc.cancel()
    }

    @Test fun explicitUserJoinFailureRethrowsVoiceExceptionAndClearsContinuity() = runBlocking {
        val http = FakeHttp { url, _ ->
            when (url) {
                "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))
                "https://sim/parcelvoice" -> ok(parcelReply)
                "https://sim/provision" -> HttpResponse(500, ByteArray(0))
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(
            http = http,
            scope = sc,
            capabilities = { caps },
            iceRetryBaseBackoffMs = 15,
        ).apply {
            this.engine = engine
            gridKey = "agni"
        }

        controller.onRegionEntered("https://sim/seed")
        try {
            controller.joinLocal()
            fail("Explicit user join must rethrow VoiceException on failure")
        } catch (e: VoiceException) {
            assertTrue(e.isRetryable)
            assertEquals(500, e.httpStatus)
        }
        assertEquals(VoiceSessionState.FAILED, controller.state.value)
        assertFalse(
            "Explicit user join failure must clear voiceContinuityActive",
            controller.voiceContinuityActive.value,
        )
        delay(60)
        assertEquals("Explicit user join failure must not auto-retry", 1, engine.peers.size)

        sc.cancel()
    }

    @Test fun cancellingJoinInternalRethrowsWithoutClearingContinuityOrDroppingRejoinIntent() = runBlocking {
        val features2Requested = CompletableDeferred<Unit>()
        val allowFeatures2 = CompletableDeferred<Unit>()
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))

                url == "https://sim/features2" -> {
                    val _ = features2Requested.complete(Unit)
                    allowFeatures2.await()
                    ok(mapOf("VoiceServerType" to "webrtc"))
                }

                url == "https://sim/parcelvoice" -> ok(parcelReply)

                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())

                url == "https://sim/provision" -> ok(answerReply)

                url == "https://sim/signaling" -> ok(emptyMap())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(http, sc, capabilities = { caps }).apply {
            this.engine = engine
            gridKey = "agni"
        }

        // 1. Multiagent rejoin cancelled inside joinInternal must rethrow CancellationException,
        //    keep voiceContinuityActive = true, and preserve pendingMultiagentForRejoin.
        controller.onRegionEntered("https://sim/seed")
        controller.joinMultiagent("group-chan-cancel", "group-cred-cancel", callLabel = "Cancel Test Call")
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertTrue(controller.voiceContinuityActive.value)

        controller.onDisconnected(preserveIntent = true)
        engine.peers[0].signal.awaitCondition(what = "peer 0 closed") { engine.peers[0].closed }
        val _ = controller.state.awaitState(what = "IDLE after disconnect") { it == VoiceSessionState.IDLE }
        assertTrue(controller.voiceContinuityActive.value)

        val multiOfferStarted = CompletableDeferred<Unit>()
        val multiCaughtCancellation = CompletableDeferred<Boolean>()
        engine.configure = { peer ->
            peer.suspendOfferHook = {
                val _ = multiOfferStarted.complete(Unit)
                awaitCancellation()
            }
        }
        val cancelledMultiJob = sc.launch {
            try {
                controller.onRegionEntered("https://sim/seed")
                val _ = multiCaughtCancellation.complete(false)
            } catch (e: CancellationException) {
                val _ = multiCaughtCancellation.complete(true)
                throw e
            }
        }
        withTimeout(5_000) { multiOfferStarted.await() }
        cancelledMultiJob.cancelAndJoin()

        assertTrue("Expected CancellationException to be rethrown", withTimeout(5_000) { multiCaughtCancellation.await() })
        assertTrue("voiceContinuityActive must remain true on cancellation", controller.voiceContinuityActive.value)
        assertEquals("Cancelled joinInternal must detach session and reset state to IDLE", VoiceSessionState.IDLE, controller.state.value)
        assertEquals("Cancelled joinInternal must cancel and clear all mirrorJobs", 0, controller.activeMirrorJobCountForTesting())
        assertTrue("Cancelled VoiceChannelSession peer must be closed", engine.peers.last().closed)
        assertTrue("pendingMultiagentForRejoin must remain set on cancellation", controller.hasPendingMultiagentForRejoinForTesting())
        assertNull("Cancellation must not record a failure message", controller.failure.value)

        // Subsequent region entry must still rejoin the preserved pendingMultiagentForRejoin.
        engine.configure = {}
        controller.onRegionEntered("https://sim/seed")
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertTrue(controller.voiceContinuityActive.value)
        val lastMultiProvision = bodies(http, "https://sim/provision").last { it["logout"] != true }
        assertEquals("multiagent", lastMultiProvision["channel_type"])
        assertEquals("group-chan-cancel", lastMultiProvision["channel"])
        assertEquals("group-cred-cancel", lastMultiProvision["credentials"])

        // 2. Spatial pendingParcelForRejoin cancelled inside joinInternal for the same regionGeneration
        //    must detach session, leak 0 mirrorJobs, and preserve pendingParcelForRejoin and voiceContinuityActive.
        controller.joinLocal()
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertTrue(controller.voiceContinuityActive.value)

        val spatialOfferStarted = CompletableDeferred<Unit>()
        val spatialCaughtCancellation = CompletableDeferred<Boolean>()
        engine.configure = { peer ->
            peer.suspendOfferHook = {
                val _ = spatialOfferStarted.complete(Unit)
                awaitCancellation()
            }
        }
        val cancelledSpatialJob = sc.launch {
            try {
                controller.onRegionEntered(
                    seedUrl = "https://sim/seed2",
                    featuresCapUrl = "https://sim/features2",
                    seedAlreadyFetched = true,
                )
                val _ = spatialCaughtCancellation.complete(false)
            } catch (e: CancellationException) {
                val _ = spatialCaughtCancellation.complete(true)
                throw e
            }
        }
        withTimeout(5_000) { features2Requested.await() }
        val _ = controller.refreshParcelVoice()
        assertTrue("Parcel info should queue while availability is Unknown", controller.hasPendingParcelForRejoinForTesting())

        val _ = allowFeatures2.complete(Unit)
        withTimeout(5_000) { spatialOfferStarted.await() }
        cancelledSpatialJob.cancelAndJoin()

        assertTrue("Expected CancellationException to be rethrown for spatial join", withTimeout(5_000) { spatialCaughtCancellation.await() })
        assertTrue("voiceContinuityActive must remain true on spatial cancellation", controller.voiceContinuityActive.value)
        assertEquals("Cancelled spatial join must reset state to IDLE", VoiceSessionState.IDLE, controller.state.value)
        assertEquals("Cancelled spatial join must leak 0 mirrorJobs", 0, controller.activeMirrorJobCountForTesting())
        assertTrue("Cancelled spatial peer must be closed", engine.peers.last().closed)
        assertTrue(
            "pendingParcelForRejoin must be preserved when cancelled in the same regionGeneration",
            controller.hasPendingParcelForRejoinForTesting(),
        )
        sc.cancel()
    }

    @Test fun cancellingVoiceChannelSessionJoinTransitionsToClosedAndClosesPeer() = runBlocking {
        val http = FakeHttp { url, _ ->
            when (url) {
                "https://sim/provision" -> ok(answerReply)
                "https://sim/signaling" -> ok(emptyMap())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val offerStarted = CompletableDeferred<Unit>()
        engine.configure = { peer ->
            peer.suspendOfferHook = {
                val _ = offerStarted.complete(Unit)
                awaitCancellation()
            }
        }
        val session = VoiceChannelSession(
            signaling = VoiceSignaling(http),
            caps = { caps },
            engine = engine,
            parentScope = sc,
            gridKey = { "agni" },
        )

        val caughtCancellation = CompletableDeferred<Boolean>()
        val joinJob = sc.launch {
            try {
                session.join(
                    spec = VoiceChannelSpec.Multiagent("chan-close", "cred-close"),
                    primary = true,
                    availability = VoiceAvailability.WebRtc,
                )
                val _ = caughtCancellation.complete(false)
            } catch (e: CancellationException) {
                val _ = caughtCancellation.complete(true)
                throw e
            }
        }
        withTimeout(5_000) { offerStarted.await() }
        assertEquals(VoiceSessionState.CONNECTING, session.state.value)

        joinJob.cancelAndJoin()

        assertTrue("Expected CancellationException to propagate", withTimeout(5_000) { caughtCancellation.await() })
        assertEquals("Cancelled VoiceChannelSession must transition to CLOSED", VoiceSessionState.CLOSED, session.state.value)
        assertNull("Cancelled VoiceChannelSession must not record a failure", session.failure.value)
        assertEquals(1, engine.peers.size)
        assertTrue("Cancelled VoiceChannelSession must close its peer", engine.peers[0].closed)

        // Subsequent leave() must be an idempotent no-op.
        session.leave()
        assertEquals(VoiceSessionState.CLOSED, session.state.value)
        sc.cancel()
    }

    @Test fun regionTransitionCancellingInFlightMultiagentRejoinPreservesIntentAndRejoinsInNewRegion() = runBlocking {
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed1" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))
                url == "https://sim/seed2" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))
                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())
                url == "https://sim/provision" -> ok(answerReply)
                url == "https://sim/signaling" -> ok(emptyMap())
                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(http, sc, capabilities = { caps }).apply {
            this.engine = engine
            gridKey = "agni"
        }

        // 1. Join a multiagent call and simulate involuntary disconnect so pendingMultiagentForRejoin is set.
        controller.onRegionEntered("https://sim/seed1")
        controller.joinMultiagent("group-chan-cross", "group-cred-cross", callLabel = "Cross Region Call")
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertTrue(controller.voiceContinuityActive.value)

        controller.onDisconnected(preserveIntent = true)
        engine.peers[0].signal.awaitCondition(what = "peer 0 closed") { engine.peers[0].closed }
        val _ = controller.state.awaitState(what = "IDLE after disconnect") { it == VoiceSessionState.IDLE }
        assertTrue(controller.hasPendingMultiagentForRejoinForTesting())

        // 2. Start region 1 entry which suspends inside joinInternal(pendingMulti).
        val region1OfferStarted = CompletableDeferred<Unit>()
        engine.configure = { peer ->
            peer.suspendOfferHook = {
                val _ = region1OfferStarted.complete(Unit)
                awaitCancellation()
            }
        }
        val region1Job = sc.launch {
            controller.onRegionEntered("https://sim/seed1")
        }
        withTimeout(5_000) { region1OfferStarted.await() }
        val region1Peer = engine.peers.last()

        // 3. Cross into region 2: region 2 increments regionGeneration and region 1 is cancelled.
        //    Even when regionGeneration has already advanced, pendingMultiagentForRejoin must survive
        //    so region 2 rejoins the multiagent call cleanly.
        engine.configure = {}
        region1Job.cancel()
        controller.onRegionEntered("https://sim/seed2")
        region1Job.join()

        assertTrue("Region 1 cancelled peer must be closed", region1Peer.closed)
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertTrue(controller.voiceContinuityActive.value)
        assertFalse("pendingMultiagentForRejoin should be consumed after region 2 join succeeds", controller.hasPendingMultiagentForRejoinForTesting())
        val lastProvision = bodies(http, "https://sim/provision").last { it["logout"] != true }
        assertEquals("multiagent", lastProvision["channel_type"])
        assertEquals("group-chan-cross", lastProvision["channel"])
        assertEquals("group-cred-cross", lastProvision["credentials"])

        // 4. Explicit disconnect (preserveIntent = false) during a cancelled rejoin must NOT ghost-rejoin.
        controller.onDisconnected(preserveIntent = true)
        engine.peers.last().signal.awaitCondition(what = "region 2 peer closed") { engine.peers.last().closed }
        val _ = controller.state.awaitState(what = "IDLE after second disconnect") { it == VoiceSessionState.IDLE }
        assertTrue(controller.hasPendingMultiagentForRejoinForTesting())

        val region3OfferStarted = CompletableDeferred<Unit>()
        engine.configure = { peer ->
            peer.suspendOfferHook = {
                val _ = region3OfferStarted.complete(Unit)
                awaitCancellation()
            }
        }
        val region3Job = sc.launch {
            controller.onRegionEntered("https://sim/seed1")
        }
        withTimeout(5_000) { region3OfferStarted.await() }
        val provisionsBeforeExplicitDisconnect = bodies(http, "https://sim/provision").count { it["logout"] != true }

        region3Job.cancel()
        controller.onDisconnected(preserveIntent = false)
        region3Job.join()

        assertFalse("Explicit disconnect must clear pendingMultiagentForRejoin", controller.hasPendingMultiagentForRejoinForTesting())
        assertEquals(VoiceSessionState.IDLE, controller.state.value)
        assertEquals(0, controller.activeMirrorJobCountForTesting())
        assertFalse(controller.voiceContinuityActive.value)

        engine.configure = {}
        controller.onRegionEntered("https://sim/seed2")
        assertEquals(VoiceSessionState.IDLE, controller.state.value)
        assertEquals(
            "Explicit disconnect must not ghost-rejoin on subsequent region entry",
            provisionsBeforeExplicitDisconnect,
            bodies(http, "https://sim/provision").count { it["logout"] != true },
        )
        sc.cancel()
    }

    @Test fun simulatorFeaturesCapUrlRetriesTransientFailureAndJoinsQueuedParcelVoice() = runBlocking {
        val featuresAttempts = AtomicInteger(0)
        val firstFailureObserved = CompletableDeferred<Unit>()
        val http = FakeHttp { url, body ->
            when {
                url == "https://sim/seed1" -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc")))

                url == "https://sim/features-flaky" -> {
                    when (featuresAttempts.incrementAndGet()) {
                        1 -> {
                            val _ = firstFailureObserved.complete(Unit)
                            HttpResponse(503, ByteArray(0))
                        }

                        2 -> throw IOException("Simulated mobile network reset")

                        else -> ok(mapOf("VoiceServerType" to "webrtc"))
                    }
                }

                url == "https://sim/parcelvoice" -> ok(parcelReply)

                url == "https://sim/provision" && body.contains("logout") -> ok(emptyMap())

                url == "https://sim/provision" -> ok(answerReply)

                url == "https://sim/signaling" -> ok(emptyMap())

                else -> HttpResponse(404, ByteArray(0))
            }
        }
        val sc = scope()
        val engine = FakeEngine()
        val controller = VoiceController(http, sc, capabilities = { caps }).apply {
            this.engine = engine
            gridKey = "agni"
            simulatorFeaturesRetryBaseBackoffMs = 25L
        }

        // Join spatial voice in region 1 so spatialJoinDesired is true.
        controller.onRegionEntered("https://sim/seed1")
        controller.joinLocal()
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertEquals(1, engine.peers.size)

        // Enter region 2 where SimulatorFeatures cap URL suffers transient failures before recovering.
        val entryJob = sc.launch {
            controller.onRegionEntered(
                seedUrl = "https://sim/seed2",
                featuresCapUrl = "https://sim/features-flaky",
                seedAlreadyFetched = true,
            )
        }
        withTimeout(5_000) { firstFailureObserved.await() }
        // Queue parcel voice while availability is still Unknown during retry backoff.
        assertEquals(VoiceAvailability.Unknown, controller.availability.value)
        val _ = controller.refreshParcelVoice()
        assertTrue(controller.hasPendingParcelForRejoinForTesting())

        // Notify network handover to wake retry promptly on the recovered network.
        controller.onNetworkHandover()
        withTimeout(5_000) { entryJob.join() }

        assertEquals(3, featuresAttempts.get())
        assertEquals(VoiceAvailability.WebRtc, controller.availability.value)
        assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
        assertEquals(2, engine.peers.size)
        assertTrue(controller.voiceContinuityActive.value)
        sc.cancel()
    }

    @Test fun resumeAudioFocusRestoresFocusForListenOnlyAndModeratorMutedWithoutEnablingMic() = runBlocking {
        val http = modHttp()
        val engine = FakeEngine().apply {
            configure = { it.micCaptureAttached = false }
        }
        val sc = scope()
        val listenOnlySession = modSession(http, engine, sc)
        // Before connecting, resumeAudioFocus returns false safely.
        assertFalse(listenOnlySession.resumeAudioFocus())

        listenOnlySession.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val listenOnlyPeer = engine.peers.last()
        assertTrue(listenOnlySession.listenOnly.value)
        assertEquals(false, listenOnlyPeer.micEnabled)

        listenOnlyPeer.simulateFocusSuspended(true)
        assertTrue(listenOnlySession.audioFocusSuspended.value)

        // Denied focus keeps audioFocusSuspended true.
        listenOnlyPeer.reacquireSucceeds = false
        assertFalse(listenOnlySession.resumeAudioFocus())
        assertTrue(listenOnlySession.audioFocusSuspended.value)
        assertEquals(false, listenOnlyPeer.micEnabled)

        // Granted focus clears audioFocusSuspended without enabling mic or leaving listen-only.
        listenOnlyPeer.reacquireSucceeds = true
        assertTrue(listenOnlySession.resumeAudioFocus())
        assertFalse(listenOnlySession.audioFocusSuspended.value)
        assertTrue(listenOnlySession.listenOnly.value)
        assertEquals(false, listenOnlyPeer.micEnabled)
        assertEquals(2, listenOnlyPeer.resumeFocusCalls)
        listenOnlySession.leave()

        // Moderator-muted session can also resume audio focus while staying muted.
        val self = UUID(61, 62)
        engine.configure = { it.micCaptureAttached = true }
        val modMutedSession = modSession(http, engine, sc, local = self)
        modMutedSession.join(VoiceChannelSpec.Local(), primary = true, availability = VoiceAvailability.WebRtc)
        val modPeer = engine.peers.last()
        modPeer.channel.open()
        modPeer.channel.incoming("""{"$self":{"j":{"p":true}}}""")
        val _ = modMutedSession.participants.awaitState(what = "self joined") { self in it }
        modPeer.channel.incoming("""{"m":{"$self":true}}""")
        val _ = modMutedSession.moderatorMuted.awaitState(what = "moderator muted") { it }
        assertEquals(false, modPeer.micEnabled)

        modPeer.simulateFocusSuspended(true)
        assertTrue(modMutedSession.audioFocusSuspended.value)
        assertTrue(modMutedSession.resumeAudioFocus())
        assertFalse(modMutedSession.audioFocusSuspended.value)
        assertTrue(modMutedSession.moderatorMuted.value)
        assertEquals(false, modPeer.micEnabled)
        modMutedSession.leave()
        sc.cancel()
    }
    companion object {
        private const val ANSWER_SDP = "v=0\r\no=- 2 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/2\r\n"
        private const val REOFFER_ANSWER_SDP = "v=0\r\no=- 3 3 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/2\r\na=ice-ufrag:newufrag\r\n"
        private const val OFFER_SDP = "v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n" +
            "m=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/1\r\na=fmtp:111 minptime=10;useinbandfec=1\r\n" +
            "m=application 9 DTLS/SCTP 5000\r\na=sctp-port:5000\r\n"
        private const val RESTART_OFFER_SDP = "v=0\r\no=- 1 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\n" +
            "m=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/1\r\na=fmtp:111 minptime=10;useinbandfec=1\r\na=ice-ufrag:restart1\r\n" +
            "m=application 9 DTLS/SCTP 5000\r\na=sctp-port:5000\r\n"
    }
}
