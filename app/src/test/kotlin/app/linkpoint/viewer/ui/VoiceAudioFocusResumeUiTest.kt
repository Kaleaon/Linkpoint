package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.voice.IceServerConfig
import app.linkpoint.core.voice.VoiceController
import app.linkpoint.core.voice.VoiceDataChannel
import app.linkpoint.core.voice.VoiceDataChannelListener
import app.linkpoint.core.voice.VoiceEngine
import app.linkpoint.core.voice.VoicePeerConnection
import app.linkpoint.core.voice.VoicePeerListener
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.core.voice.VoiceSignaling
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class VoiceAudioFocusResumeUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeDataChannel : VoiceDataChannel {
        override var listener: VoiceDataChannelListener? = null
        override var isOpen: Boolean = false
        override fun send(text: String): Boolean = isOpen
        override fun close() {
            isOpen = false
        }
        fun open() {
            isOpen = true
            listener?.onOpen()
        }
        fun incoming(text: String) {
            listener?.onMessage(text)
        }
    }

    private class FakePeer(
        private val micCaptureAttached: Boolean,
    ) : VoicePeerConnection {
        override var listener: VoicePeerListener? = null
        val channel = FakeDataChannel()

        @Volatile var micEnabled: Boolean? = null

        @Volatile var focusSuspended: Boolean = false

        @Volatile var reacquireSucceeds: Boolean = true
        var resumeFocusCalls: Int = 0
        var closed: Boolean = false

        override fun createDataChannel(label: String): VoiceDataChannel = channel
        override fun addMicrophoneTrack(): Boolean = micCaptureAttached
        override suspend fun createOffer(iceRestart: Boolean): String = OFFER_SDP
        override suspend fun setLocalDescription(sdp: String) = Unit
        override fun updateIceServers(iceServers: List<IceServerConfig>) = Unit
        override suspend fun setRemoteDescription(sdp: String) = Unit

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

        override fun close() {
            closed = true
        }
    }

    private class FakeVoiceEngine(
        private val micCaptureAttached: Boolean,
    ) : VoiceEngine {
        val peers = mutableListOf<FakePeer>()
        override fun createPeerConnection(iceServers: List<IceServerConfig>): VoicePeerConnection = FakePeer(micCaptureAttached).also { peers += it }
    }

    private fun fakeVoiceHttp(): Http {
        val parcelReply = mapOf(
            "parcel_local_id" to 42,
            "region_name" to "Test Region",
            "voice_credentials" to mapOf(
                "channel_uri" to "sip:spatial-channel",
                "channel_credentials" to "spatial-cred",
                "voice_server_type" to "webrtc",
            ),
        )
        val answerReply = mapOf(
            "viewer_session" to "vs-ui-1",
            "jsep" to mapOf("type" to "answer", "sdp" to ANSWER_SDP),
            "ice_servers" to listOf(mapOf("urls" to listOf("stun:server.example:3478"))),
        )
        return object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = when {
                url.contains("parcelvoice") -> HttpResponse(200, Llsd.toXml(parcelReply).toByteArray())
                url.contains("provision") -> HttpResponse(200, Llsd.toXml(answerReply).toByteArray())
                else -> HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
            }
        }
    }

    private fun installConnectedVoiceSession(
        voice: VoiceController,
        micCaptureAttached: Boolean,
    ): FakePeer {
        val engine = FakeVoiceEngine(micCaptureAttached)
        val sessionCaps = mapOf(
            "ProvisionVoiceAccountRequest" to "https://sim/provision",
            "ParcelVoiceInfoRequest" to "https://sim/parcelvoice",
        )
        // Use a dedicated VoiceController-compatible fake HTTP via reflection-free field wiring on ViewerSession?
        // ViewerSession.voice already exists; swap its engine and join via its configured capabilities if present,
        // or test directly with VoiceController when caps are injected.
        voice.engine = engine
        val capsField = VoiceController::class.java.getDeclaredField("capabilities")
        capsField.isAccessible = true
        capsField.set(voice, { sessionCaps })
        val signalingField = VoiceController::class.java.getDeclaredField("signaling")
        signalingField.isAccessible = true
        signalingField.set(voice, VoiceSignaling(fakeVoiceHttp()))
        runBlocking {
            voice.joinLocal()
        }
        return engine.peers.last()
    }

    @Test
    fun shouldUseDirectHoldToTalkPillReturnsFalseWhenAudioFocusSuspended() {
        assertFalse(
            shouldUseDirectHoldToTalkPill(
                voiceState = VoiceSessionState.CONNECTED,
                pttEnabled = true,
                pttToggleMode = false,
                listenOnly = false,
                moderatorMuted = false,
                audioFocusSuspended = true,
            ),
        )
        assertTrue(
            shouldUseDirectHoldToTalkPill(
                voiceState = VoiceSessionState.CONNECTED,
                pttEnabled = true,
                pttToggleMode = false,
                listenOnly = false,
                moderatorMuted = false,
                audioFocusSuspended = false,
            ),
        )
    }

    @Test
    fun suspendedBannerMeetsTouchTargetHasContentDescriptionAndInvokesResume() {
        var resumeClicks = 0
        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = LayoutPacks.DEFAULT,
            ) {
                Box(Modifier.width(360.dp)) {
                    VoiceAudioFocusSuspendedBanner(
                        onResumeAudio = { resumeClicks++ },
                    )
                }
            }
        }

        val banner = composeRule.onNodeWithTag("voice_audio_focus_suspended_banner")
        val resumeButton = composeRule.onNodeWithTag("voice_resume_audio_button")

        val _ = banner.assertIsDisplayed()
        val _ = resumeButton.assertIsDisplayed()
        val _ = resumeButton.assertHeightIsAtLeast(48.dp)
        val _ = resumeButton.assertTextContains("Resume Audio", substring = true)
        assertNotNull(resumeButton.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ContentDescription))

        val _ = resumeButton.performClick()
        assertEquals(1, resumeClicks)
    }

    @Test
    fun cockpitPillShowsPausedStatusAndOneTapResumesListenOnlyUserWithoutUnmutingMic() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val voice = host.session.voice
        val peer = installConnectedVoiceSession(voice, micCaptureAttached = false)

        try {
            assertEquals(VoiceSessionState.CONNECTED, voice.state.value)
            assertTrue(voice.listenOnly.value)
            assertTrue(voice.microphoneMuted.value)

            peer.simulateFocusSuspended(true)

            composeRule.setContent {
                LinkpointTheme(
                    palette = Palettes.ALL.first(),
                    layout = LayoutPacks.DEFAULT,
                ) {
                    VoiceCockpitPill(
                        host = host,
                        onOpenControls = {},
                    )
                }
            }

            val pill = composeRule.onNodeWithTag("voice_cockpit_pill")
            val _ = pill.assertIsDisplayed()
            val _ = pill.assertTextContains("Audio Paused", substring = true)
            assertEquals(
                "Audio paused by another app",
                pill.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription),
            )

            // Denied focus keeps Audio Paused visible.
            peer.reacquireSucceeds = false
            val _ = pill.performClick()
            composeRule.waitForIdle()
            assertTrue(voice.audioFocusSuspended.value)
            val _ = pill.assertTextContains("Audio Paused", substring = true)

            // Granted focus restores audio and returns pill to Listen while keeping mic muted.
            peer.reacquireSucceeds = true
            val _ = pill.performClick()
            composeRule.waitForIdle()
            assertFalse(voice.audioFocusSuspended.value)
            assertTrue(voice.listenOnly.value)
            assertTrue(voice.microphoneMuted.value)
            assertEquals(false, peer.micEnabled)
            val _ = pill.assertTextContains("Listen", substring = true)
        } finally {
            runBlocking { voice.leave() }
        }
    }

    @Test
    fun controlsSheetShowsSuspendedBannerAndResumesModeratorMutedUserWithoutUnmutingMic() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val voice = host.session.voice
        val selfId = UUID.fromString("66666666-6666-6666-6666-666666666666")
        voice.localAgentId = selfId
        val peer = installConnectedVoiceSession(voice, micCaptureAttached = true)

        try {
            peer.channel.open()
            peer.channel.incoming("""{"$selfId":{"j":{"p":true}}}""")
            peer.channel.incoming("""{"m":{"$selfId":true}}""")
            peer.simulateFocusSuspended(true)

            composeRule.setContent {
                LinkpointTheme(
                    palette = Palettes.ALL.first(),
                    layout = LayoutPacks.DEFAULT,
                ) {
                    Box(Modifier.width(380.dp)) {
                        VoiceControlsSheet(
                            host = host,
                            embeddedInSheet = true,
                        )
                    }
                }
            }

            composeRule.waitForIdle()
            val banner = composeRule.onNodeWithTag("voice_audio_focus_suspended_banner")
            val resumeButton = composeRule.onNodeWithTag("voice_resume_audio_button")
            val _ = banner.assertIsDisplayed()
            val _ = resumeButton.assertIsDisplayed()
            val _ = resumeButton.assertHeightIsAtLeast(48.dp)

            // Denied focus keeps banner visible.
            peer.reacquireSucceeds = false
            val _ = resumeButton.performClick()
            composeRule.waitForIdle()
            assertTrue(voice.audioFocusSuspended.value)
            val _ = banner.assertIsDisplayed()

            // Granted focus hides banner and keeps moderator mute + mic mute intact.
            peer.reacquireSucceeds = true
            val _ = resumeButton.performClick()
            composeRule.waitForIdle()
            assertFalse(voice.audioFocusSuspended.value)
            assertTrue(voice.moderatorMuted.value)
            assertTrue(voice.microphoneMuted.value)
            assertEquals(false, peer.micEnabled)
            banner.assertDoesNotExist()
        } finally {
            runBlocking { voice.leave() }
        }
    }

    companion object {
        private const val OFFER_SDP =
            "v=0\r\no=- 1 1 IN IP4 0.0.0.0\r\ns=-\r\nt=0 0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/2\r\n"
        private const val ANSWER_SDP =
            "v=0\r\no=- 2 2 IN IP4 0.0.0.0\r\ns=-\r\nt=0 0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/2\r\n"
    }
}
