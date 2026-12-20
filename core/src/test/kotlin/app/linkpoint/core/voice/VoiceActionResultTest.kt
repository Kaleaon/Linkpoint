package app.linkpoint.core.voice

import app.linkpoint.core.FakeHttp
import app.linkpoint.core.createTestViewerSession
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.UUID

/**
 * Verifies every typed [VoiceFailure] branch across [VoiceChannelSession], [VoiceController],
 * [app.linkpoint.core.ViewerSession], and [app.linkpoint.core.ViewerSessionChatHandler],
 * including structured concurrency (`CancellationException` rethrow).
 */
class VoiceActionResultTest {

    private class StubDataChannel : VoiceDataChannel {
        override var listener: VoiceDataChannelListener? = null
        override var isOpen: Boolean = true
        override fun send(text: String): Boolean = true
        override fun close() {
            isOpen = false
        }
    }

    private class StubPeer(
        private val micAttached: Boolean,
    ) : VoicePeerConnection {
        override var listener: VoicePeerListener? = null
        override fun createDataChannel(label: String): VoiceDataChannel = StubDataChannel()
        override fun addMicrophoneTrack(): Boolean = micAttached
        override fun setMicrophoneEnabled(enabled: Boolean) {}
        override suspend fun createOffer(iceRestart: Boolean): String = "v=0\r\no=- 1 1 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/2\r\n"
        override suspend fun setLocalDescription(sdp: String) {}
        override suspend fun setRemoteDescription(sdp: String) {}
        override fun close() {}
    }

    private class StubEngine(
        @Volatile var micAttached: Boolean = true,
    ) : VoiceEngine {
        override fun createPeerConnection(iceServers: List<IceServerConfig>): VoicePeerConnection = StubPeer(micAttached)
    }

    private fun provisionReplyXml(): ByteArray = Llsd.toXml(
        mapOf(
            "viewer_session" to "vs-1",
            "jsep" to mapOf(
                "type" to "answer",
                "sdp" to "v=0\r\no=- 2 2 IN IP4 127.0.0.1\r\ns=-\r\nt=0 0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000/2\r\n",
            ),
        ),
    ).toByteArray()

    @Test
    fun voiceSessionModerationReturnsMissingCapabilityAndSignalingErrors() = runTest {
        val target = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val httpStatus = intArrayOf(200)
        var throwError: Exception? = null
        val http = FakeHttp { _, _ ->
            throwError?.let { throw it }
            HttpResponse(httpStatus[0], ByteArray(0))
        }
        val caps = mutableMapOf<String, String>()
        val session = VoiceChannelSession(
            signaling = VoiceSignaling(http),
            caps = { caps.toMap() },
            engine = StubEngine(),
            parentScope = backgroundScope,
            gridKey = { "agni" },
        )

        val missingCap = session.moderateMuteAllResult()
        assertEquals(
            VoiceActionResult.Failure(VoiceFailure.MissingCapability("SpatialVoiceModerationRequest")),
            missingCap,
        )

        caps["SpatialVoiceModerationRequest"] = "https://sim/mod"
        httpStatus[0] = 403
        val forbidden = session.moderateMuteResult(target)
        assertTrue(forbidden is VoiceActionResult.Failure)
        val forbiddenReason = (forbidden as VoiceActionResult.Failure).reason
        assertTrue(forbiddenReason is VoiceFailure.SignalingError)
        assertEquals(403, (forbiddenReason as VoiceFailure.SignalingError).httpCode)

        throwError = IOException("connection reset")
        val networkFailure = session.moderateUnmuteResult(target)
        assertTrue(networkFailure is VoiceActionResult.Failure)
        val networkReason = (networkFailure as VoiceActionResult.Failure).reason
        assertTrue(networkReason is VoiceFailure.SignalingError)
        assertEquals("connection reset", networkReason.detail)

        throwError = null
        httpStatus[0] = 200
        assertEquals(VoiceActionResult.Success, session.moderateUnmuteAllResult())
    }

    @Test
    fun voiceSessionModerationRethrowsCancellationException() = runTest {
        val started = CompletableDeferred<Unit>()
        val http = FakeHttp { _, _ ->
            started.complete(Unit)
            CompletableDeferred<HttpResponse>().await()
        }
        val session = VoiceChannelSession(
            signaling = VoiceSignaling(http),
            caps = { mapOf("SpatialVoiceModerationRequest" to "https://sim/mod") },
            engine = StubEngine(),
            parentScope = backgroundScope,
            gridKey = { "agni" },
        )
        var caughtCancellation = false
        val job = launch {
            try {
                val _ = session.moderateMuteAllResult()
            } catch (e: CancellationException) {
                caughtCancellation = true
                throw e
            }
        }
        started.await()
        job.cancel()
        job.join()
        assertTrue(caughtCancellation)
    }

    @Test
    fun voiceControllerModerationReturnsNoActiveSessionWhenIdle() = runTest {
        val controller = VoiceController(
            http = FakeHttp { _, _ -> HttpResponse(200, ByteArray(0)) },
            scope = backgroundScope,
            capabilities = { emptyMap() },
        )
        val target = UUID.fromString("22222222-2222-2222-2222-222222222222")
        assertTrue(controller.moderateMuteResult(target).failureOrNull is VoiceFailure.NoActiveSession)
        assertTrue(controller.moderateUnmuteResult(target).failureOrNull is VoiceFailure.NoActiveSession)
        assertTrue(controller.moderateMuteAllResult().failureOrNull is VoiceFailure.NoActiveSession)
        assertTrue(controller.moderateUnmuteAllResult().failureOrNull is VoiceFailure.NoActiveSession)
    }

    @Test
    fun voiceControllerRejoinCoversNoActiveSessionMissingEngineAndListenOnlyFallback() = runTest {
        val http = FakeHttp { url, _ ->
            when {
                url.endsWith("/provision") -> HttpResponse(200, provisionReplyXml())
                else -> HttpResponse(200, ByteArray(0))
            }
        }
        val caps = mapOf("ProvisionVoiceAccountRequest" to "https://sim/provision")
        val controller = VoiceController(
            http = http,
            scope = backgroundScope,
            capabilities = { caps },
        )

        // 1. No active channel
        val noActive = controller.rejoinActiveWithMicrophoneResult()
        assertTrue(noActive.failureOrNull is VoiceFailure.NoActiveSession)
        assertNotNull(controller.failure.value)

        // 2. Join in listen-only mode, then drop engine -> MissingVoiceEngine + failure populated
        val engine = StubEngine(micAttached = false)
        controller.engine = engine
        controller.joinLocal()
        assertTrue(controller.listenOnly.value)

        controller.engine = null
        val missingEngine = controller.rejoinActiveWithMicrophoneResult()
        assertTrue(missingEngine.failureOrNull is VoiceFailure.MissingVoiceEngine)
        assertTrue(controller.failure.value?.contains("voice engine", ignoreCase = true) == true)

        // 3. Restore engine still without mic -> ListenOnlyFallback + failure populated
        controller.engine = engine
        val listenOnly = controller.rejoinActiveWithMicrophoneResult()
        assertTrue(listenOnly.failureOrNull is VoiceFailure.ListenOnlyFallback)
        assertNotNull(controller.failure.value)

        // 4. Enable mic capture -> Success
        engine.micAttached = true
        val ok = controller.rejoinActiveWithMicrophoneResult()
        assertEquals(VoiceActionResult.Success, ok)
        controller.leave()
    }

    @Test
    fun viewerSessionVoiceCallAndSwitchMethodsReturnTypedFailures() = runBlocking {
        var chatRequestStatus = 502
        val http = FakeHttp { url, _ ->
            when {
                url.endsWith("/chat-session") -> HttpResponse(chatRequestStatus, ByteArray(0))
                else -> HttpResponse(200, ByteArray(0))
            }
        }
        val sc = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = createTestViewerSession(http = http, scope = sc)
            val callId = UUID.fromString("33333333-3333-3333-3333-333333333333")

            // Missing ChatSessionRequest capability
            val missingStart = session.startVoiceCallResult(callId, "Builders", isGroupCall = true)
            assertEquals(
                VoiceActionResult.Failure(VoiceFailure.MissingCapability("ChatSessionRequest")),
                missingStart,
            )

            // Missing incoming call -> NoActiveSession
            assertTrue(session.acceptVoiceCallResult(null).failureOrNull is VoiceFailure.NoActiveSession)
            assertTrue(session.declineVoiceCallResult(null).failureOrNull is VoiceFailure.NoActiveSession)

            // Missing active multiagent call -> NoActiveSession
            assertTrue(session.switchToActiveCallResult().failureOrNull is VoiceFailure.NoActiveSession)

            // Missing voice engine on spatial switch -> MissingVoiceEngine
            val missingEngineSwitch = session.switchToSpatialVoiceResult()
            assertTrue(missingEngineSwitch.failureOrNull is VoiceFailure.MissingVoiceEngine)
            assertNotNull(session.voice.failure.value)

            // Missing ProvisionVoiceAccountRequest cap when engine is installed
            session.voice.engine = StubEngine(micAttached = true)
            val missingProvision = session.switchToSpatialVoiceResult()
            assertEquals(
                VoiceActionResult.Failure(VoiceFailure.MissingCapability("ProvisionVoiceAccountRequest")),
                missingProvision,
            )

            // HTTP 502 on ChatSessionRequest -> SignalingError(httpCode = 502)
            val capsField = session.javaClass.getDeclaredField("_capabilities").apply { isAccessible = true }

            @Suppress("UNCHECKED_CAST")
            val capsFlow = capsField.get(session) as kotlinx.coroutines.flow.MutableStateFlow<Map<String, String>>
            capsFlow.value = mapOf("ChatSessionRequest" to "https://sim/chat-session")

            val httpErr = session.startVoiceCallResult(callId, "Builders", isGroupCall = true)
            val errReason = httpErr.failureOrNull
            assertTrue(errReason is VoiceFailure.SignalingError)
            assertEquals(502, (errReason as VoiceFailure.SignalingError).httpCode)

            val incoming = IncomingVoiceCall(
                callId = callId.toString(),
                sessionId = callId,
                callerName = "Alice",
                sessionName = "Alice",
            )
            val declineErr = session.declineVoiceCallResult(incoming)
            assertEquals(502, (declineErr.failureOrNull as? VoiceFailure.SignalingError)?.httpCode)

            val acceptErr = session.acceptVoiceCallResult(incoming)
            assertEquals(502, (acceptErr.failureOrNull as? VoiceFailure.SignalingError)?.httpCode)

            // HTTP 200 on decline -> Success
            chatRequestStatus = 200
            assertEquals(VoiceActionResult.Success, session.declineVoiceCallResult(incoming))
        } finally {
            sc.cancel()
        }
    }
}
