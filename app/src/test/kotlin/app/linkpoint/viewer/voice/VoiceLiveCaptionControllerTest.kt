package app.linkpoint.viewer.voice

import android.speech.SpeechRecognizer
import app.linkpoint.core.voice.VoiceParticipant
import app.linkpoint.core.voice.VoiceSessionState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.time.Instant
import java.util.TimeZone
import java.util.UUID

class VoiceLiveCaptionControllerTest {

    private class FakeRecognizerClient : VoiceCaptionRecognizerClient {
        var startCount = 0
        var stopCount = 0
        var releaseCount = 0
        var activeRingBuffer: VoiceCaptionPcmRingBuffer? = null
        var callback: VoiceCaptionRecognizerCallback? = null

        override fun start(ringBuffer: VoiceCaptionPcmRingBuffer, callback: VoiceCaptionRecognizerCallback) {
            startCount++
            activeRingBuffer = ringBuffer
            this.callback = callback
        }

        override fun stop() {
            stopCount++
        }

        override fun release() {
            releaseCount++
        }
    }

    @Test
    fun unsupportedApiBelow33GatesToggleAudioTapAndRecognizer() {
        val recognizer = FakeRecognizerClient()
        var tapEnabled = false
        var tapSink: VoiceRemoteAudioSink? = null

        val controller = VoiceLiveCaptionController(
            isSupportedProvider = { false },
            recognizerClient = recognizer,
            setAudioTap = { enabled, sink ->
                tapEnabled = enabled
                tapSink = sink
            },
            resolveSpeakerName = { null },
            initialEnabled = true,
        )

        assertFalse(controller.state.value.supported)
        assertFalse(controller.state.value.enabled)
        assertFalse(controller.state.value.active)

        controller.setEnabled(true)
        controller.onVoiceSessionStateChanged(VoiceSessionState.CONNECTED)

        assertFalse(controller.state.value.enabled)
        assertFalse(controller.state.value.active)
        assertFalse(tapEnabled)
        assertNull(tapSink)
        assertEquals(0, recognizer.startCount)
    }

    @Test
    fun lifecycleStartsTapAndRecognizerOnlyWhenEnabledAndConnected() {
        val recognizer = FakeRecognizerClient()
        var tapEnabled = false
        var tapSink: VoiceRemoteAudioSink? = null

        val controller = VoiceLiveCaptionController(
            isSupportedProvider = { true },
            recognizerClient = recognizer,
            setAudioTap = { enabled, sink ->
                tapEnabled = enabled
                tapSink = sink
            },
            resolveSpeakerName = { null },
            initialEnabled = false,
        )

        // Connected while opted out -> stays inactive.
        controller.onVoiceSessionStateChanged(VoiceSessionState.CONNECTED)
        assertFalse(tapEnabled)
        assertEquals(0, recognizer.startCount)
        assertFalse(controller.state.value.active)

        // Opt in mid-call -> starts tap and recognizer, feeds PCM into ring buffer.
        controller.setEnabled(true)
        assertTrue(tapEnabled)
        assertNotNull(tapSink)
        assertEquals(1, recognizer.startCount)
        assertTrue(controller.state.value.active)
        assertFalse(controller.ringBuffer.isClosed)

        val pcm = ByteBuffer.allocate(320).order(ByteOrder.LITTLE_ENDIAN)
        repeat(160) { pcm.putShort(1234) }
        pcm.flip()
        tapSink?.onRemoteAudioData(pcm, 16, 16_000, 1, 160, 0L)
        assertEquals(320, controller.ringBuffer.availableBytes)

        // Disconnecting voice stops tap, closes ring buffer, stops recognizer.
        controller.onVoiceSessionStateChanged(VoiceSessionState.CLOSED)
        assertFalse(tapEnabled)
        assertNull(tapSink)
        assertTrue(controller.ringBuffer.isClosed)
        assertEquals(1, recognizer.stopCount)
        assertFalse(controller.state.value.active)
    }

    @Test
    fun attributesPartialAndFinalCaptionsToHighestEnergyRemoteSpeaker() {
        val recognizer = FakeRecognizerClient()
        val localId = UUID.randomUUID()
        val aliceId = UUID.randomUUID()
        val bobId = UUID.randomUUID()
        val names = mapOf(
            localId to "Local Resident",
            aliceId to "Alice Linden",
            bobId to "Bob Builder",
        )
        var nowMs = 1_000L

        val controller = VoiceLiveCaptionController(
            isSupportedProvider = { true },
            recognizerClient = recognizer,
            setAudioTap = { _, _ -> },
            resolveSpeakerName = { names[it] },
            localAgentIdProvider = { localId },
            initialEnabled = true,
            speakerHoldWindowMs = 2_500L,
            clockMs = { nowMs },
        )

        controller.onVoiceSessionStateChanged(VoiceSessionState.CONNECTED)
        // Local user has highest level, Alice is louder than Bob -> Alice wins (local ignored).
        controller.onParticipantsUpdated(
            mapOf(
                localId to VoiceParticipant(agentId = localId, level = 0.99f, speaking = true),
                aliceId to VoiceParticipant(agentId = aliceId, level = 0.72f, speaking = true),
                bobId to VoiceParticipant(agentId = bobId, level = 0.35f, speaking = true),
            ),
        )

        recognizer.callback?.onPartialCaption("hello from")
        val partialState = controller.state.value
        assertEquals("Alice Linden", partialState.partialSegment?.speakerName)
        assertEquals("hello from", partialState.partialSegment?.text)
        assertFalse(partialState.partialSegment?.isFinal ?: true)
        assertEquals(1, partialState.visibleLines(2).size)

        // Speech energy drops just before ASR finalizes -> hold window retains Alice.
        nowMs += 800L
        controller.onParticipantsUpdated(
            mapOf(
                aliceId to VoiceParticipant(agentId = aliceId, level = 0.0f, speaking = false),
                bobId to VoiceParticipant(agentId = bobId, level = 0.0f, speaking = false),
            ),
        )
        recognizer.callback?.onFinalCaption("hello from the welcome hub")

        val afterFirstFinal = controller.state.value
        assertNull(afterFirstFinal.partialSegment)
        assertEquals(1, afterFirstFinal.segments.size)
        assertEquals("Alice Linden", afterFirstFinal.segments[0].speakerName)
        assertEquals("hello from the welcome hub", afterFirstFinal.segments[0].text)
        assertTrue(afterFirstFinal.segments[0].isFinal)

        // Bob starts speaking next.
        nowMs += 500L
        controller.onParticipantsUpdated(
            mapOf(
                aliceId to VoiceParticipant(agentId = aliceId, level = 0.0f, speaking = false),
                bobId to VoiceParticipant(agentId = bobId, level = 0.85f, speaking = true),
            ),
        )
        recognizer.callback?.onPartialCaption("welcome aboard")

        val visible = controller.state.value.visibleLines(maxLines = 2)
        assertEquals(2, visible.size)
        assertEquals("Alice Linden", visible[0].speakerName)
        assertEquals("Bob Builder", visible[1].speakerName)
        assertFalse(visible[1].isFinal)

        val transcript = controller.state.value.formatTranscript { "12:00:00" }
        assertEquals(
            "[12:00:00] Alice Linden: hello from the welcome hub\n[12:00:00] Bob Builder: welcome aboard",
            transcript,
        )
    }

    @Test
    fun recoverableErrorClearsPartialWhileFatalErrorSurfacesTypedError() {
        val recognizer = FakeRecognizerClient()
        val controller = VoiceLiveCaptionController(
            isSupportedProvider = { true },
            recognizerClient = recognizer,
            setAudioTap = { _, _ -> },
            resolveSpeakerName = { null },
            initialEnabled = true,
        )
        controller.onVoiceSessionStateChanged(VoiceSessionState.CONNECTED)
        recognizer.callback?.onPartialCaption("testing")
        assertNotNull(controller.state.value.partialSegment)

        recognizer.callback?.onRecognizerError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT, recoverable = true)
        assertNull(controller.state.value.partialSegment)
        assertNull(controller.state.value.error)

        recognizer.callback?.onRecognizerError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, recoverable = false)
        assertEquals(VoiceCaptionError.LANGUAGE_UNAVAILABLE, controller.state.value.error)

        controller.clearTranscript()
        assertNull(controller.state.value.error)
        assertTrue(controller.state.value.segments.isEmpty())
    }

    @Test
    fun mapErrorCoversAllVoiceCaptionErrorVariants() {
        assertEquals(
            VoiceCaptionError.LANGUAGE_UNAVAILABLE,
            VoiceLiveCaptionController.mapError(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED),
        )
        assertEquals(
            VoiceCaptionError.LANGUAGE_UNAVAILABLE,
            VoiceLiveCaptionController.mapError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE),
        )
        assertEquals(
            VoiceCaptionError.RECOGNIZER_BUSY,
            VoiceLiveCaptionController.mapError(SpeechRecognizer.ERROR_RECOGNIZER_BUSY),
        )
        assertEquals(
            VoiceCaptionError.AUDIO_INTERRUPTED,
            VoiceLiveCaptionController.mapError(SpeechRecognizer.ERROR_AUDIO),
        )
        assertEquals(
            VoiceCaptionError.UNAVAILABLE,
            VoiceLiveCaptionController.mapError(SpeechRecognizer.ERROR_CLIENT),
        )
    }

    @Test
    fun refreshLocaleRestartsActivePipelinePreservingSegmentsAndNoOpsWhenIdle() {
        val recognizer = FakeRecognizerClient()
        var tapEnabled = false
        val controller = VoiceLiveCaptionController(
            isSupportedProvider = { true },
            recognizerClient = recognizer,
            setAudioTap = { enabled, _ -> tapEnabled = enabled },
            resolveSpeakerName = { "Alice Linden" },
            initialEnabled = false,
        )

        // Idle and disabled -> safe no-op.
        controller.refreshLocale()
        assertEquals(0, recognizer.startCount)
        assertEquals(0, recognizer.stopCount)
        assertFalse(tapEnabled)

        // Enabled but disconnected -> still a safe no-op.
        controller.setEnabled(true)
        controller.refreshLocale()
        assertEquals(0, recognizer.startCount)
        assertEquals(0, recognizer.stopCount)
        assertFalse(tapEnabled)

        // Active mid-call with finalized transcript, partial caption, and error.
        controller.onVoiceSessionStateChanged(VoiceSessionState.CONNECTED)
        assertEquals(1, recognizer.startCount)
        assertTrue(tapEnabled)
        recognizer.callback?.onFinalCaption("Hello from the welcome hub")
        recognizer.callback?.onPartialCaption("Switching language")
        recognizer.callback?.onRecognizerError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE, recoverable = false)
        assertEquals(1, controller.state.value.segments.size)
        assertEquals(VoiceCaptionError.LANGUAGE_UNAVAILABLE, controller.state.value.error)

        // Locale refresh restarts recognizer, preserves finalized segments, and clears stale partial/error.
        controller.refreshLocale()
        assertEquals(1, recognizer.stopCount)
        assertEquals(2, recognizer.startCount)
        assertTrue(tapEnabled)
        assertTrue(controller.state.value.active)
        assertFalse(controller.ringBuffer.isClosed)
        assertEquals(1, controller.state.value.segments.size)
        assertEquals("Hello from the welcome hub", controller.state.value.segments[0].text)
        assertNull(controller.state.value.partialSegment)
        assertNull(controller.state.value.error)

        // Disconnected again -> refreshLocale is a safe no-op.
        controller.onVoiceSessionStateChanged(VoiceSessionState.CLOSED)
        assertEquals(2, recognizer.stopCount)
        assertFalse(tapEnabled)
        controller.refreshLocale()
        assertEquals(2, recognizer.stopCount)
        assertEquals(2, recognizer.startCount)
        assertFalse(tapEnabled)
    }

    @Test
    fun formatCaptionTimestampZeroPadsAndTracksDefaultTimeZone() {
        val previousZone = TimeZone.getDefault()
        try {
            val epochMs = Instant.parse("2026-06-15T04:07:09Z").toEpochMilli()

            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            assertEquals("04:07:09", VoiceCaptionState.formatCaptionTimestamp(epochMs))

            TimeZone.setDefault(TimeZone.getTimeZone("GMT-05:00"))
            assertEquals("23:07:09", VoiceCaptionState.formatCaptionTimestamp(epochMs))
        } finally {
            TimeZone.setDefault(previousZone)
        }
    }
}
