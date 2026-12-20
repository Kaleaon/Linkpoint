package app.linkpoint.core.voice

import app.linkpoint.core.FakeHttp
import app.linkpoint.core.TestSignal
import app.linkpoint.core.awaitState
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Behavioral unit tests for [VoiceController]:
 * - Hold-to-Talk & Toggle Push-to-Talk transitions
 * - Moderator self-mute resetting active PTT state without auto-unmuting on moderator lift
 * - Per-speaker volume persistence across mixer reopen & participant rejoin
 * - Multiagent call preservation across region crossings and switching back to spatial voice
 */
class VoiceControllerBehaviorTest {

    private class FakeDataChannel : VoiceDataChannel {
        override var listener: VoiceDataChannelListener? = null
        override var isOpen: Boolean = false
        val sent = CopyOnWriteArrayList<String>()
        val sentSignal = TestSignal()
        override fun send(text: String): Boolean {
            if (!isOpen) return false
            sent += text
            sentSignal.signal()
            return true
        }
        override fun close() {
            isOpen = false
        }
        fun open() {
            isOpen = true
            listener?.onOpen()
        }
        fun incoming(text: String) = listener?.onMessage(text)
    }

    private class FakePeer : VoicePeerConnection {
        override var listener: VoicePeerListener? = null
        val channel = FakeDataChannel()

        @Volatile var micEnabled: Boolean? = null

        @Volatile var micCaptureAttached: Boolean = true

        @Volatile var focusSuspended: Boolean = false

        @Volatile var reacquireSucceeds: Boolean = true
        var resumeFocusCalls: Int = 0
        var closed = false
        override fun createDataChannel(label: String): VoiceDataChannel = channel
        override fun addMicrophoneTrack(): Boolean = micCaptureAttached
        override suspend fun createOffer(iceRestart: Boolean): String = OFFER_SDP
        override suspend fun setLocalDescription(sdp: String) = Unit
        override fun updateIceServers(iceServers: List<IceServerConfig>) = Unit
        override suspend fun setRemoteDescription(sdp: String) = Unit
        override fun setMicrophoneEnabled(enabled: Boolean) {
            if (enabled && focusSuspended) {
                if (reacquireSucceeds) {
                    focusSuspended = false
                    listener?.onAudioFocusSuspendedChanged(false)
                    micEnabled = true
                } else {
                    micEnabled = false
                    listener?.onAudioFocusSuspendedChanged(true)
                }
                return
            }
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
        override fun close() {
            closed = true
        }
    }

    private class FakeEngine : VoiceEngine {
        val peers = CopyOnWriteArrayList<FakePeer>()
        var configure: (FakePeer) -> Unit = {}
        override fun createPeerConnection(iceServers: List<IceServerConfig>): VoicePeerConnection {
            val peer = FakePeer()
            configure(peer)
            peers += peer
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
            "channel_uri" to "sip:spatial-channel",
            "channel_credentials" to "spatial-cred",
            "voice_server_type" to "webrtc",
        ),
    )

    private val answerReply = mapOf(
        "viewer_session" to "vs-123",
        "jsep" to mapOf("type" to "answer", "sdp" to ANSWER_SDP),
        "ice_servers" to listOf(mapOf("urls" to listOf("stun:server.example:3478"))),
    )

    private fun fakeHttp(provisionBodies: CopyOnWriteArrayList<String> = CopyOnWriteArrayList()) = FakeHttp { url, body ->
        when {
            url == "https://sim/parcelvoice" -> HttpResponse(200, Llsd.toXml(parcelReply).toByteArray())

            url == "https://sim/provision" && body.contains("logout") -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

            url == "https://sim/provision" -> {
                provisionBodies += body
                HttpResponse(200, Llsd.toXml(answerReply).toByteArray())
            }

            url == "https://sim/signaling" -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

            else -> HttpResponse(404, ByteArray(0))
        }
    }

    private fun newScope() = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Test
    fun holdToTalkAndTogglePttTransitionsControlMicrophone() = runBlocking {
        val sc = newScope()
        try {
            val engine = FakeEngine()
            val controller = VoiceController(fakeHttp(), sc) { caps }.also { it.engine = engine }
            controller.joinLocal()
            val peer = engine.peers.last()

            // Enable Hold-to-Talk: microphone starts muted.
            controller.setPttEnabled(true)
            controller.setPttToggleMode(false)
            assertTrue(controller.pttEnabled.value)
            assertFalse(controller.pttToggleMode.value)
            assertFalse(controller.pttActive.value)
            assertTrue(controller.microphoneMuted.value)
            assertEquals(false, peer.micEnabled)

            // Press and hold opens microphone.
            controller.setUserPttState(true)
            assertTrue(controller.pttActive.value)
            assertFalse(controller.microphoneMuted.value)
            assertEquals(true, peer.micEnabled)

            // Release mutes microphone.
            controller.setUserPttState(false)
            assertFalse(controller.pttActive.value)
            assertTrue(controller.microphoneMuted.value)
            assertEquals(false, peer.micEnabled)

            // Toggle mode alternates open and muted on tap.
            controller.setPttToggleMode(true)
            controller.toggleUserPttState()
            assertTrue(controller.pttActive.value)
            assertFalse(controller.microphoneMuted.value)
            assertEquals(true, peer.micEnabled)

            controller.toggleUserPttState()
            assertFalse(controller.pttActive.value)
            assertTrue(controller.microphoneMuted.value)
            assertEquals(false, peer.micEnabled)

            // Switching back from Toggle to Hold releases latched transmission.
            controller.toggleUserPttState()
            assertTrue(controller.pttActive.value)
            controller.setPttToggleMode(false)
            assertFalse(controller.pttActive.value)
            assertTrue(controller.microphoneMuted.value)
            assertEquals(false, peer.micEnabled)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun moderatorSelfMuteResetsPttAndDoesNotAutoUnmuteWhenLifted() = runBlocking {
        val sc = newScope()
        try {
            val selfId = UUID.fromString("11111111-1111-1111-1111-111111111111")
            val engine = FakeEngine()
            val controller = VoiceController(fakeHttp(), sc) { caps }.also {
                it.engine = engine
                it.localAgentId = selfId
            }
            controller.setPttEnabled(true)
            controller.setPttToggleMode(true)
            controller.joinLocal()
            val peer = engine.peers.last()
            peer.channel.open()

            // Self joins and begins transmitting via Toggle PTT.
            peer.channel.incoming("""{"$selfId":{"j":{"p":true}}}""")
            val _ = controller.participants.awaitState(timeoutMs = 1_500L, what = "self joined") { selfId in it }
            controller.toggleUserPttState()
            assertTrue(controller.pttActive.value)
            assertFalse(controller.microphoneMuted.value)
            assertEquals(true, peer.micEnabled)

            // Moderator mutes local user on spatial channel -> cuts mic & resets PTT to false.
            peer.channel.incoming("""{"m":{"$selfId":true}}""")
            val _ = controller.pttActive.awaitState(timeoutMs = 1_500L, what = "ptt reset") { !it }
            val _ = controller.microphoneMuted.awaitState(timeoutMs = 1_500L, what = "mic muted") { it }
            assertFalse(controller.pttActive.value)
            assertTrue(controller.microphoneMuted.value)
            assertEquals(false, peer.micEnabled)

            // Moderator lifts mute -> mic MUST stay muted until resident engages PTT again.
            peer.channel.incoming("""{"m":{"$selfId":false}}""")
            val _ = controller.participants.awaitState(timeoutMs = 1_500L, what = "moderator mute lifted") { it[selfId]?.muted == false }
            assertFalse(controller.pttActive.value)
            assertTrue(controller.microphoneMuted.value)
            assertEquals(false, peer.micEnabled)

            // Resident engages PTT again -> mic opens.
            controller.toggleUserPttState()
            assertTrue(controller.pttActive.value)
            assertFalse(controller.microphoneMuted.value)
            assertEquals(true, peer.micEnabled)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun peerVolumePersistsInitializesFromGainAndReappliesOnRejoin() = runBlocking {
        val sc = newScope()
        try {
            val speakerA = UUID.fromString("22222222-2222-2222-2222-222222222222")
            val speakerB = UUID.fromString("33333333-3333-3333-3333-333333333333")
            val engine = FakeEngine()
            val controller = VoiceController(fakeHttp(), sc) { caps }.also { it.engine = engine }
            controller.joinLocal()
            val peer = engine.peers.last()
            peer.channel.open()

            // Default volume when no override and no server gain.
            assertEquals(0.5f, controller.peerVolumeFor(VoiceParticipant(speakerA)), 0.001f)

            // Server-reported gain normalized against SlData.SET_GAIN_SCALE (220).
            assertEquals(0.5f, controller.peerVolumeFor(VoiceParticipant(speakerB, gain = 110)), 0.001f)
            assertEquals(1.0f, controller.peerVolumeFor(VoiceParticipant(speakerB, gain = 220)), 0.001f)

            // User adjusts speakerA volume to 75%; value persists across mixer queries.
            controller.setPeerVolume(speakerA, 0.75f)
            assertEquals(0.75f, controller.peerVolumeFor(VoiceParticipant(speakerA)), 0.001f)
            assertEquals(0.75f, controller.peerVolumes.value[speakerA]!!, 0.001f)

            // When speakerA joins (or leaves and rejoins), saved volume is automatically re-applied.
            peer.channel.sent.clear()
            peer.channel.incoming("""{"$speakerA":{"j":{"p":true}}}""")
            peer.channel.sentSignal.awaitCondition(timeoutMs = 1_500L, what = "speakerA initial gain frame") {
                peer.channel.sent.any { it == SlData.gainFrame(speakerA, 0.75f, initialJoin = true) }
            }

            // SpeakerA leaves and rejoins -> saved volume is re-applied again.
            peer.channel.incoming("""{"$speakerA":{"l":true}}""")
            val _ = controller.participants.awaitState(timeoutMs = 1_500L, what = "speakerA left") { speakerA !in it }
            peer.channel.sent.clear()
            peer.channel.incoming("""{"$speakerA":{"j":{"p":true}}}""")
            peer.channel.sentSignal.awaitCondition(timeoutMs = 1_500L, what = "speakerA rejoin gain frame") {
                peer.channel.sent.any { it == SlData.gainFrame(speakerA, 0.75f, initialJoin = true) }
            }
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun multiagentCallPreservedAcrossRegionCrossingAndSwitchesCleanlyToSpatial() = runBlocking {
        val sc = newScope()
        try {
            val provisionBodies = CopyOnWriteArrayList<String>()
            val engine = FakeEngine()
            val controller = VoiceController(fakeHttp(provisionBodies), sc) { caps }.also { it.engine = engine }

            controller.joinMultiagent("sip:group-call", "group-cred")
            assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
            assertFalse(controller.isSpatialChannel.value)
            assertTrue(provisionBodies.last().contains("multiagent"))
            assertTrue(provisionBodies.last().contains("sip:group-call"))

            // Crossing into a new region preserves the active multiagent call.
            val callPeer = engine.peers.last()
            controller.onRegionEntered(
                seedUrl = "https://new-sim/seed",
                prefetchedFeatures = mapOf("VoiceServerType" to "webrtc"),
                seedAlreadyFetched = true,
            )
            assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
            assertFalse(controller.isSpatialChannel.value)
            assertFalse(callPeer.closed)

            // Switching back to Nearby Spatial leaves the multiagent call and joins local.
            controller.joinLocal()
            assertTrue(callPeer.closed)
            assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
            assertTrue(controller.isSpatialChannel.value)
            assertTrue(provisionBodies.last().contains("local"))
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun externalFocusLossSyncsMuteAndAllowsOneTapAndPttRecovery() = runBlocking {
        val sc = newScope()
        try {
            val engine = FakeEngine()
            val controller = VoiceController(fakeHttp(), sc) { caps }.also { it.engine = engine }
            controller.joinLocal()
            val peer = engine.peers.last()

            // Initially unmuted in open-mic mode.
            assertFalse(controller.microphoneMuted.value)
            assertFalse(controller.audioFocusSuspended.value)
            assertEquals(true, peer.micEnabled)

            // External AUDIOFOCUS_LOSS suspends mic -> UI mute state reflects suspended mic.
            peer.simulateFocusSuspended(true)
            val _ = controller.audioFocusSuspended.awaitState(timeoutMs = 1_500L, what = "focus suspended") { it }
            val _ = controller.microphoneMuted.awaitState(timeoutMs = 1_500L, what = "mic muted on focus loss") { it }
            assertTrue(controller.audioFocusSuspended.value)
            assertTrue(controller.microphoneMuted.value)
            assertEquals(false, peer.micEnabled)

            // If Android denies focus re-acquisition, UI stays muted.
            peer.reacquireSucceeds = false
            controller.setMicrophoneMuted(false)
            assertTrue(controller.audioFocusSuspended.value)
            assertTrue(controller.microphoneMuted.value)
            assertEquals(false, peer.micEnabled)

            // Once Android grants focus, tapping unmute recovers mic without rejoining.
            peer.reacquireSucceeds = true
            controller.setMicrophoneMuted(false)
            val _ = controller.audioFocusSuspended.awaitState(timeoutMs = 1_500L, what = "focus restored") { !it }
            val _ = controller.microphoneMuted.awaitState(timeoutMs = 1_500L, what = "mic unmuted") { !it }
            assertFalse(controller.audioFocusSuspended.value)
            assertFalse(controller.microphoneMuted.value)
            assertEquals(true, peer.micEnabled)

            // In PTT mode, external focus loss clears pttActive and pressing PTT recovers focus.
            controller.setPttEnabled(true)
            controller.setUserPttState(true)
            assertTrue(controller.pttActive.value)
            assertFalse(controller.microphoneMuted.value)

            peer.simulateFocusSuspended(true)
            val _ = controller.audioFocusSuspended.awaitState(timeoutMs = 1_500L, what = "ptt focus suspended") { it }
            val _ = controller.pttActive.awaitState(timeoutMs = 1_500L, what = "ptt cleared on focus loss") { !it }
            val _ = controller.microphoneMuted.awaitState(timeoutMs = 1_500L, what = "mic muted on ptt focus loss") { it }
            assertFalse(controller.pttActive.value)
            assertTrue(controller.microphoneMuted.value)

            controller.setUserPttState(true)
            val _ = controller.audioFocusSuspended.awaitState(timeoutMs = 1_500L, what = "ptt focus restored") { !it }
            val _ = controller.pttActive.awaitState(timeoutMs = 1_500L, what = "ptt active") { it }
            val _ = controller.microphoneMuted.awaitState(timeoutMs = 1_500L, what = "mic unmuted on ptt") { !it }
            assertTrue(controller.pttActive.value)
            assertFalse(controller.microphoneMuted.value)
            assertEquals(true, peer.micEnabled)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun focusRestoreNeverUnmutesManuallyMutedOrModeratorMutedUser() = runBlocking {
        val sc = newScope()
        try {
            val selfId = UUID.fromString("44444444-4444-4444-4444-444444444444")
            val engine = FakeEngine()
            val controller = VoiceController(fakeHttp(), sc) { caps }.also {
                it.engine = engine
                it.localAgentId = selfId
            }
            controller.joinLocal()
            val peer = engine.peers.last()
            peer.channel.open()
            peer.channel.incoming("""{"$selfId":{"j":{"p":true}}}""")
            val _ = controller.participants.awaitState(timeoutMs = 1_500L, what = "self joined") { selfId in it }

            // User manually mutes mic.
            controller.setMicrophoneMuted(true)
            assertTrue(controller.microphoneMuted.value)
            assertEquals(false, peer.micEnabled)

            // Transient focus loss + gain must NOT unmute manually muted user.
            peer.simulateFocusSuspended(true)
            val _ = controller.audioFocusSuspended.awaitState(timeoutMs = 1_500L, what = "focus suspended") { it }
            peer.simulateFocusSuspended(false)
            val _ = controller.audioFocusSuspended.awaitState(timeoutMs = 1_500L, what = "focus restored") { !it }
            assertTrue(controller.microphoneMuted.value)

            // User unmutes, then moderator mutes user.
            controller.setMicrophoneMuted(false)
            assertFalse(controller.microphoneMuted.value)
            peer.channel.incoming("""{"m":{"$selfId":true}}""")
            val _ = controller.moderatorMuted.awaitState(timeoutMs = 1_500L, what = "moderator muted") { it }
            val _ = controller.microphoneMuted.awaitState(timeoutMs = 1_500L, what = "mic muted by moderator") { it }

            // Focus loss + gain must NOT unmute moderator-muted user.
            peer.simulateFocusSuspended(true)
            val _ = controller.audioFocusSuspended.awaitState(timeoutMs = 1_500L, what = "focus suspended") { it }
            peer.simulateFocusSuspended(false)
            val _ = controller.audioFocusSuspended.awaitState(timeoutMs = 1_500L, what = "focus restored") { !it }
            assertTrue(controller.moderatorMuted.value)
            assertTrue(controller.microphoneMuted.value)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun resumeAudioFocusRestoresAudioForListenOnlyModeratorMutedMutedAndPttUsersWithoutUnmutingMic() = runBlocking {
        val sc = newScope()
        try {
            // 1. Listen-only / permissionless user (no microphone capture track)
            val listenOnlyEngine = FakeEngine().apply {
                configure = { it.micCaptureAttached = false }
            }
            val listenOnlyController = VoiceController(fakeHttp(), sc) { caps }.also {
                it.engine = listenOnlyEngine
            }
            // Returns false when idle.
            assertFalse(listenOnlyController.resumeAudioFocus())

            listenOnlyController.joinLocal()
            val listenOnlyPeer = listenOnlyEngine.peers.single()
            assertTrue(listenOnlyController.listenOnly.value)
            assertFalse(listenOnlyController.hasMicrophoneCapture.value)
            assertTrue(listenOnlyController.microphoneMuted.value)

            listenOnlyPeer.simulateFocusSuspended(true)
            val _ = listenOnlyController.audioFocusSuspended.awaitState(timeoutMs = 1_500L, what = "listen-only focus suspended") { it }

            // Denied focus keeps suspended status visible and safe to retry.
            listenOnlyPeer.reacquireSucceeds = false
            assertFalse(listenOnlyController.resumeAudioFocus())
            assertTrue(listenOnlyController.audioFocusSuspended.value)
            assertTrue(listenOnlyController.listenOnly.value)
            assertTrue(listenOnlyController.microphoneMuted.value)

            // Granted focus restores audio without rejoining or enabling mic.
            listenOnlyPeer.reacquireSucceeds = true
            assertTrue(listenOnlyController.resumeAudioFocus())
            assertFalse(listenOnlyController.audioFocusSuspended.value)
            assertTrue(listenOnlyController.listenOnly.value)
            assertTrue(listenOnlyController.microphoneMuted.value)
            assertEquals(false, listenOnlyPeer.micEnabled)
            assertEquals(1, listenOnlyEngine.peers.size)

            // 2. Manually muted, PTT, and moderator-muted user
            val selfId = UUID.fromString("55555555-5555-5555-5555-555555555555")
            val engine = FakeEngine()
            val controller = VoiceController(fakeHttp(), sc) { caps }.also {
                it.engine = engine
                it.localAgentId = selfId
            }
            controller.joinLocal()
            val peer = engine.peers.single()
            peer.channel.open()
            peer.channel.incoming("""{"$selfId":{"j":{"p":true}}}""")
            val _ = controller.participants.awaitState(timeoutMs = 1_500L, what = "self joined") { selfId in it }

            // Manually muted open-mic user
            controller.setMicrophoneMuted(true)
            peer.simulateFocusSuspended(true)
            val _ = controller.audioFocusSuspended.awaitState(timeoutMs = 1_500L, what = "muted focus suspended") { it }
            assertTrue(controller.resumeAudioFocus())
            assertFalse(controller.audioFocusSuspended.value)
            assertTrue(controller.microphoneMuted.value)
            assertEquals(false, peer.micEnabled)

            // Push-to-Talk user (even if focus was lost while transmitting)
            controller.setPttEnabled(true)
            controller.setUserPttState(true)
            assertTrue(controller.pttActive.value)
            peer.simulateFocusSuspended(true)
            val _ = controller.audioFocusSuspended.awaitState(timeoutMs = 1_500L, what = "ptt focus suspended") { it }
            assertTrue(controller.resumeAudioFocus())
            assertFalse(controller.audioFocusSuspended.value)
            assertFalse(controller.pttActive.value)
            assertTrue(controller.microphoneMuted.value)
            assertEquals(false, peer.micEnabled)

            // Moderator-muted user
            controller.setPttEnabled(false)
            controller.setMicrophoneMuted(false)
            peer.channel.incoming("""{"m":{"$selfId":true}}""")
            val _ = controller.moderatorMuted.awaitState(timeoutMs = 1_500L, what = "mod muted") { it }
            peer.simulateFocusSuspended(true)
            val _ = controller.audioFocusSuspended.awaitState(timeoutMs = 1_500L, what = "mod muted focus suspended") { it }
            assertTrue(controller.resumeAudioFocus())
            assertFalse(controller.audioFocusSuspended.value)
            assertTrue(controller.moderatorMuted.value)
            assertTrue(controller.microphoneMuted.value)
            assertEquals(false, peer.micEnabled)
            assertEquals(1, engine.peers.size)
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun multiagentRejoinRetriesTransientErrorsViaRecoveryLoopAndReconnects() = runBlocking {
        val sc = newScope()
        try {
            val provisionBodies = CopyOnWriteArrayList<String>()
            val provisionAttempt = AtomicInteger(0)
            val http = FakeHttp { url, body ->
                when {
                    url == "https://sim/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc"))).toByteArray(),
                    )

                    url == "https://sim/provision" && body.contains("logout") ->
                        HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

                    url == "https://sim/provision" -> {
                        provisionBodies += body
                        when (provisionAttempt.incrementAndGet()) {
                            1 -> HttpResponse(200, Llsd.toXml(answerReply).toByteArray())
                            2 -> HttpResponse(500, ByteArray(0))
                            3 -> throw SocketTimeoutException("transient read timeout")
                            else -> HttpResponse(200, Llsd.toXml(answerReply).toByteArray())
                        }
                    }

                    url == "https://sim/signaling" -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val engine = FakeEngine()
            val controller = VoiceController(
                http = http,
                scope = sc,
                iceRetryBaseBackoffMs = 15L,
                capabilities = { caps },
            ).also { it.engine = engine }

            controller.onRegionEntered("https://sim/seed")
            controller.joinMultiagent("sip:group-retry", "group-retry-cred", callLabel = "Team Call")
            assertEquals(VoiceSessionState.CONNECTED, controller.state.value)
            assertTrue(controller.voiceContinuityActive.value)

            controller.onDisconnected(preserveIntent = true)
            val _ = controller.state.awaitState(timeoutMs = 1_500L, what = "IDLE after disconnect") { it == VoiceSessionState.IDLE }
            assertTrue(controller.voiceContinuityActive.value)
            assertTrue(controller.hasPendingMultiagentForRejoinForTesting())

            val continuityValues = CopyOnWriteArrayList<Boolean>()
            val collector = launch(start = CoroutineStart.UNDISPATCHED) {
                controller.voiceContinuityActive.collect { continuityValues += it }
            }

            controller.onRegionEntered("https://sim/seed")
            assertFalse(
                "pendingMultiagentForRejoin must be cleared once recovery is handed off",
                controller.hasPendingMultiagentForRejoinForTesting(),
            )
            val _ = controller.state.awaitState(timeoutMs = 3_000L, what = "CONNECTED after transient recovery retries") {
                it == VoiceSessionState.CONNECTED
            }
            assertEquals(4, provisionAttempt.get())
            assertTrue(
                "voiceContinuityActive must remain true across transient multiagent rejoin retries",
                continuityValues.all { it },
            )
            assertTrue(controller.voiceContinuityActive.value)
            assertTrue(provisionBodies.last().contains("multiagent"))
            assertTrue(provisionBodies.last().contains("sip:group-retry"))

            collector.cancel()
            controller.leave()
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun multiagentRejoinTerminatesContinuityOnNonRetryableErrorAndRetryExhaustion() = runBlocking {
        val sc = newScope()
        try {
            val provisionAttempt = AtomicInteger(0)
            var nextProvisionStatus = 200
            val http = FakeHttp { url, body ->
                when {
                    url == "https://sim/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc"))).toByteArray(),
                    )

                    url == "https://sim/provision" && body.contains("logout") ->
                        HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

                    url == "https://sim/provision" -> {
                        provisionAttempt.incrementAndGet()
                        if (nextProvisionStatus == 200) {
                            HttpResponse(200, Llsd.toXml(answerReply).toByteArray())
                        } else {
                            HttpResponse(nextProvisionStatus, ByteArray(0))
                        }
                    }

                    url == "https://sim/signaling" -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val engine = FakeEngine()
            val controller = VoiceController(
                http = http,
                scope = sc,
                iceRetryBaseBackoffMs = 15L,
                capabilities = { caps },
            ).also { it.engine = engine }

            // 1. Non-retryable HTTP 403 terminates continuity immediately without scheduling retries.
            controller.onRegionEntered("https://sim/seed")
            controller.joinMultiagent("sip:group-403", "cred-403")
            assertEquals(1, provisionAttempt.get())
            assertTrue(controller.voiceContinuityActive.value)

            controller.onDisconnected(preserveIntent = true)
            val _ = controller.state.awaitState(timeoutMs = 1_500L, what = "IDLE after disconnect") { it == VoiceSessionState.IDLE }
            assertTrue(controller.voiceContinuityActive.value)

            nextProvisionStatus = 403
            controller.onRegionEntered("https://sim/seed")
            assertEquals(VoiceSessionState.FAILED, controller.state.value)
            assertFalse(
                "Non-retryable rejoin failure must clear voiceContinuityActive",
                controller.voiceContinuityActive.value,
            )
            assertFalse(controller.hasPendingMultiagentForRejoinForTesting())
            delay(80L)
            assertEquals("Non-retryable HTTP 403 must not retry", 2, provisionAttempt.get())

            // 2. Persistent transient HTTP 503 exhausts bounded retry budget and clears continuity.
            nextProvisionStatus = 200
            controller.joinMultiagent("sip:group-503", "cred-503")
            val attemptsBeforeExhaustion = provisionAttempt.get()
            assertTrue(controller.voiceContinuityActive.value)

            controller.onDisconnected(preserveIntent = true)
            val _ = controller.state.awaitState(timeoutMs = 1_500L, what = "IDLE before exhaustion") { it == VoiceSessionState.IDLE }

            nextProvisionStatus = 503
            controller.onRegionEntered("https://sim/seed")
            val _ = controller.voiceContinuityActive.awaitState(
                timeoutMs = 3_000L,
                what = "continuity cleared after multiagent retry exhaustion",
            ) { !it }
            assertEquals(VoiceSessionState.FAILED, controller.state.value)
            assertFalse(controller.voiceContinuityActive.value)
            assertFalse(controller.hasPendingMultiagentForRejoinForTesting())
            val expectedAttempts = attemptsBeforeExhaustion + 1 + VoiceController.MAX_ICE_REPROVISION_ATTEMPTS
            assertEquals(expectedAttempts, provisionAttempt.get())
            delay(80L)
            assertEquals("No retries may run after budget exhaustion", expectedAttempts, provisionAttempt.get())
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun multiagentRejoinParksOfflineAndResumesOnNetworkHandover() = runBlocking {
        val sc = newScope()
        try {
            var online = true
            var dropOfflineOnNextProvision = false
            val provisionAttempt = AtomicInteger(0)
            val http = FakeHttp { url, body ->
                when {
                    url == "https://sim/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc"))).toByteArray(),
                    )

                    url == "https://sim/provision" && body.contains("logout") ->
                        HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

                    url == "https://sim/provision" -> {
                        provisionAttempt.incrementAndGet()
                        if (dropOfflineOnNextProvision) {
                            dropOfflineOnNextProvision = false
                            online = false
                            throw IOException("Network is unreachable")
                        }
                        HttpResponse(200, Llsd.toXml(answerReply).toByteArray())
                    }

                    url == "https://sim/signaling" -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val engine = FakeEngine()
            val controller = VoiceController(
                http = http,
                scope = sc,
                isOnline = { online },
                iceRetryBaseBackoffMs = 15L,
                capabilities = { caps },
            ).also { it.engine = engine }

            // 1. Offline when onRegionEntered runs -> parks immediately without provisioning, resumes on handover.
            controller.onRegionEntered("https://sim/seed")
            controller.joinMultiagent("sip:group-offline-1", "cred-offline-1")
            assertEquals(1, provisionAttempt.get())
            assertTrue(controller.voiceContinuityActive.value)

            controller.onDisconnected(preserveIntent = true)
            val _ = controller.state.awaitState(timeoutMs = 1_500L, what = "IDLE after disconnect") { it == VoiceSessionState.IDLE }
            online = false
            controller.onRegionEntered(
                seedUrl = "https://sim/seed",
                prefetchedFeatures = mapOf("VoiceServerType" to "webrtc"),
                seedAlreadyFetched = true,
            )
            assertFalse(controller.hasPendingMultiagentForRejoinForTesting())
            assertTrue(controller.voiceContinuityActive.value)
            delay(80L)
            assertEquals("Offline region entry must park without provisioning", 1, provisionAttempt.get())

            online = true
            controller.onNetworkHandover()
            val _ = controller.state.awaitState(timeoutMs = 2_000L, what = "CONNECTED after offline handover") {
                it == VoiceSessionState.CONNECTED
            }
            assertEquals(2, provisionAttempt.get())
            assertTrue(controller.voiceContinuityActive.value)

            // 2. Connectivity drops mid-rejoin -> parks offline recovery without spinning, resumes on handover.
            controller.onDisconnected(preserveIntent = true)
            val _ = controller.state.awaitState(timeoutMs = 1_500L, what = "IDLE before mid-rejoin drop") { it == VoiceSessionState.IDLE }
            dropOfflineOnNextProvision = true
            controller.onRegionEntered("https://sim/seed")
            assertEquals(VoiceSessionState.FAILED, controller.state.value)
            assertTrue(controller.voiceContinuityActive.value)
            assertFalse(controller.hasPendingMultiagentForRejoinForTesting())
            delay(80L)
            assertEquals("Mid-rejoin offline drop must not spin retries", 3, provisionAttempt.get())

            online = true
            controller.onNetworkHandover()
            val _ = controller.state.awaitState(timeoutMs = 2_000L, what = "CONNECTED after mid-rejoin handover") {
                it == VoiceSessionState.CONNECTED
            }
            assertEquals(4, provisionAttempt.get())
            assertTrue(controller.voiceContinuityActive.value)

            controller.leave()
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun regionEntryClearsContinuityWhenFeatureFetchExhaustsRetries() = runBlocking {
        val sc = newScope()
        try {
            val featuresAttempts = AtomicInteger(0)
            val provisionAttempt = AtomicInteger(0)
            val http = FakeHttp { url, body ->
                when {
                    url == "https://sim/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc"))).toByteArray(),
                    )

                    url == "https://sim/features-down" -> {
                        featuresAttempts.incrementAndGet()
                        HttpResponse(503, ByteArray(0))
                    }

                    url == "https://sim/parcelvoice" -> HttpResponse(200, Llsd.toXml(parcelReply).toByteArray())

                    url == "https://sim/provision" && body.contains("logout") ->
                        HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

                    url == "https://sim/provision" -> {
                        provisionAttempt.incrementAndGet()
                        HttpResponse(200, Llsd.toXml(answerReply).toByteArray())
                    }

                    url == "https://sim/signaling" -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val engine = FakeEngine()
            val controller = VoiceController(http, sc, capabilities = { caps }).also {
                it.engine = engine
                it.simulatorFeaturesRetryBaseBackoffMs = 5L
            }

            // 1. Multiagent call disconnected involuntarily; feature-fetch exhaustion clears continuity and pending rejoin.
            controller.onRegionEntered("https://sim/seed")
            controller.joinMultiagent("sip:group-feat-fail", "cred-feat-fail")
            assertEquals(1, provisionAttempt.get())
            assertTrue(controller.voiceContinuityActive.value)

            controller.onDisconnected(preserveIntent = true)
            val _ = controller.state.awaitState(timeoutMs = 1_500L, what = "IDLE after disconnect") { it == VoiceSessionState.IDLE }
            assertTrue(controller.voiceContinuityActive.value)
            assertTrue(controller.hasPendingMultiagentForRejoinForTesting())

            controller.onRegionEntered(
                seedUrl = "https://sim/seed2",
                featuresCapUrl = "https://sim/features-down",
                seedAlreadyFetched = true,
            )
            assertEquals(VoiceController.MAX_SIMULATOR_FEATURES_FETCH_ATTEMPTS, featuresAttempts.get())
            assertEquals(VoiceAvailability.Unknown, controller.availability.value)
            assertEquals(VoiceSessionState.IDLE, controller.state.value)
            assertFalse(
                "Exhausted SimulatorFeatures fetch must clear voiceContinuityActive",
                controller.voiceContinuityActive.value,
            )
            assertFalse(
                "Exhausted SimulatorFeatures fetch must clear pendingMultiagentForRejoin",
                controller.hasPendingMultiagentForRejoinForTesting(),
            )
            assertEquals("No provision attempt should occur when features are null", 1, provisionAttempt.get())

            // 2. Spatial voice crossing into a region whose feature fetch exhausts retries also clears continuity.
            controller.onRegionEntered("https://sim/seed")
            controller.joinLocal()
            assertTrue(controller.voiceContinuityActive.value)

            controller.onRegionEntered(
                seedUrl = "https://sim/seed3",
                featuresCapUrl = "https://sim/features-down",
                seedAlreadyFetched = true,
            )
            assertEquals(VoiceSessionState.IDLE, controller.state.value)
            assertFalse(
                "Spatial region crossing with exhausted feature fetch must clear voiceContinuityActive",
                controller.voiceContinuityActive.value,
            )
            assertFalse(controller.hasPendingParcelForRejoinForTesting())
        } finally {
            sc.cancel()
        }
    }

    @Test
    fun regionEntryClearsContinuityWhenAvailabilityResolvesToUnavailable() = runBlocking {
        val sc = newScope()
        try {
            val provisionAttempt = AtomicInteger(0)
            val http = FakeHttp { url, body ->
                when {
                    url == "https://sim/seed" -> HttpResponse(
                        200,
                        Llsd.toXml(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc"))).toByteArray(),
                    )

                    url == "https://sim/provision" && body.contains("logout") ->
                        HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

                    url == "https://sim/provision" -> {
                        provisionAttempt.incrementAndGet()
                        HttpResponse(200, Llsd.toXml(answerReply).toByteArray())
                    }

                    url == "https://sim/signaling" -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())

                    else -> HttpResponse(404, ByteArray(0))
                }
            }
            val engine = FakeEngine()
            val controller = VoiceController(http, sc, capabilities = { caps }).also { it.engine = engine }

            controller.onRegionEntered("https://sim/seed")
            controller.joinMultiagent("sip:group-unavail", "cred-unavail")
            assertEquals(1, provisionAttempt.get())
            assertTrue(controller.voiceContinuityActive.value)

            controller.onDisconnected(preserveIntent = true)
            val _ = controller.state.awaitState(timeoutMs = 1_500L, what = "IDLE after disconnect") { it == VoiceSessionState.IDLE }
            assertTrue(controller.voiceContinuityActive.value)
            assertTrue(controller.hasPendingMultiagentForRejoinForTesting())

            controller.resolveAvailability = { features ->
                if (features?.get("VoiceServerType") == "vivox") {
                    VoiceAvailability.Unavailable("Vivox-only region")
                } else {
                    VoiceAvailability.fromFeatures(features)
                }
            }
            controller.onRegionEntered(
                seedUrl = "https://sim/seed-vivox",
                prefetchedFeatures = mapOf("VoiceServerType" to "vivox"),
                seedAlreadyFetched = true,
            )

            assertEquals(VoiceAvailability.Unavailable("Vivox-only region"), controller.availability.value)
            assertEquals(VoiceSessionState.IDLE, controller.state.value)
            assertFalse(
                "Unavailable/non-WebRTC region must clear voiceContinuityActive",
                controller.voiceContinuityActive.value,
            )
            assertFalse(
                "Unavailable/non-WebRTC region must clear pendingMultiagentForRejoin",
                controller.hasPendingMultiagentForRejoinForTesting(),
            )
            assertEquals("No provision attempt should occur on an Unavailable region", 1, provisionAttempt.get())
        } finally {
            sc.cancel()
        }
    }

    companion object {
        private const val OFFER_SDP = "v=0\r\no=- 1 1 IN IP4 0.0.0.0\r\ns=-\r\nt=0 0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/2\r\n"
        private const val ANSWER_SDP = "v=0\r\no=- 2 2 IN IP4 0.0.0.0\r\ns=-\r\nt=0 0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/2\r\n"
    }
}
