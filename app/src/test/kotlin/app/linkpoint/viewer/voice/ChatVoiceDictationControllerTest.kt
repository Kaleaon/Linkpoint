package app.linkpoint.viewer.voice

import android.speech.SpeechRecognizer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatVoiceDictationControllerTest {

    private class FakeSpeechRecognizerClient(
        var throwOnStart: Boolean = false,
    ) : SpeechRecognizerClient {
        var activeCallback: SpeechRecognitionCallback? = null
        var startCalls = 0
        var stopCalls = 0
        var cancelCalls = 0
        var destroyCalls = 0
        var lastLanguageTag: String? = null

        override fun setCallback(callback: SpeechRecognitionCallback?) {
            this.activeCallback = callback
        }

        override fun startListening(languageTag: String?) {
            startCalls++
            lastLanguageTag = languageTag
            if (throwOnStart) {
                throw IllegalStateException("Recognizer failed to start")
            }
        }

        override fun stopListening() {
            stopCalls++
        }

        override fun cancel() {
            cancelCalls++
        }

        override fun destroy() {
            destroyCalls++
        }
    }

    private class FakeVoiceMicCoordinator(
        var sessionActive: Boolean = false,
        var muted: Boolean = true,
    ) : VoiceMicCoordinator {
        val muteCalls = mutableListOf<Boolean>()

        override fun isVoiceSessionActive(): Boolean = sessionActive

        override fun isVoiceMicLive(): Boolean = sessionActive && !muted

        override fun setVoiceMicMuted(muted: Boolean) {
            this.muted = muted
            muteCalls += muted
        }
    }

    private class StubLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry.createUnsafe(this)
        override val lifecycle: Lifecycle = registry
    }

    @Test
    fun stateTransitionsFromIdleThroughListeningPartialAndFinalResult() {
        val client = FakeSpeechRecognizerClient()
        val controller = ChatVoiceDictationController(clientFactory = { client })

        assertEquals(DictationState.Idle, controller.state.value)

        controller.startListening("en-US")
        assertEquals(1, client.startCalls)
        assertEquals("en-US", client.lastLanguageTag)
        assertEquals(
            DictationState.Listening(partialText = "", voiceMicTemporarilyMuted = false),
            controller.state.value,
        )

        client.activeCallback?.onReadyForSpeech()
        client.activeCallback?.onPartialResults("Hello ")
        assertEquals(
            DictationState.Listening(partialText = "Hello", voiceMicTemporarilyMuted = false),
            controller.state.value,
        )

        client.activeCallback?.onPartialResults("Hello everyone")
        assertEquals(
            DictationState.Listening(partialText = "Hello everyone", voiceMicTemporarilyMuted = false),
            controller.state.value,
        )

        client.activeCallback?.onResults("Hello everyone in local chat")
        val result = controller.state.value as DictationState.Result
        assertEquals("Hello everyone in local chat", result.finalText)
        assertTrue(result.sequence > 0L)

        controller.acknowledgeOutcome()
        assertEquals(DictationState.Idle, controller.state.value)
    }

    @Test
    fun repeatedIdenticalResultsIncrementSequenceForStateFlowDelivery() {
        val client = FakeSpeechRecognizerClient()
        val controller = ChatVoiceDictationController(clientFactory = { client })

        controller.startListening()
        client.activeCallback?.onResults("hello")
        val first = controller.state.value as DictationState.Result

        controller.startListening()
        client.activeCallback?.onResults("hello")
        val second = controller.state.value as DictationState.Result

        assertEquals("hello", first.finalText)
        assertEquals("hello", second.finalText)
        assertTrue(second.sequence > first.sequence)
    }

    @Test
    fun errorRecoveryAllowsRestartingDictationCleanly() {
        val client = FakeSpeechRecognizerClient()
        val controller = ChatVoiceDictationController(clientFactory = { client })

        controller.startListening()
        client.activeCallback?.onError(SpeechRecognizer.ERROR_NO_MATCH)

        val err = controller.state.value as DictationState.Error
        assertEquals(SpeechRecognizer.ERROR_NO_MATCH, err.errorCode)
        assertTrue(err.recoverable)
        assertTrue(err.message.isNotBlank())

        // Can start listening again directly from Error state
        controller.startListening()
        assertTrue(controller.state.value is DictationState.Listening)
        client.activeCallback?.onResults("Recovered phrase")
        val recovered = controller.state.value as DictationState.Result
        assertEquals("Recovered phrase", recovered.finalText)
    }

    @Test
    fun insufficientPermissionsErrorIsMarkedNonRecoverable() {
        val client = FakeSpeechRecognizerClient()
        val controller = ChatVoiceDictationController(clientFactory = { client })

        controller.startListening()
        client.activeCallback?.onError(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS)

        val err = controller.state.value as DictationState.Error
        assertEquals(SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS, err.errorCode)
        assertFalse(err.recoverable)
    }

    @Test
    fun stopListeningDelegatesAndCancelResetsToIdle() {
        val client = FakeSpeechRecognizerClient()
        val controller = ChatVoiceDictationController(clientFactory = { client })

        controller.startListening()
        controller.stopListening()
        assertEquals(1, client.stopCalls)
        assertTrue(controller.state.value is DictationState.Listening)

        controller.cancel()
        assertEquals(1, client.cancelCalls)
        assertEquals(DictationState.Idle, controller.state.value)
    }

    @Test
    fun liveSpatialVoiceMicIsTemporarilyMutedAndRestoredOnResult() {
        val client = FakeSpeechRecognizerClient()
        val voiceMic = FakeVoiceMicCoordinator(sessionActive = true, muted = false)
        val controller = ChatVoiceDictationController(
            clientFactory = { client },
            voiceMicCoordinator = voiceMic,
        )

        controller.startListening()
        assertTrue("Spatial voice mic must be muted during dictation", voiceMic.muted)
        assertEquals(listOf(true), voiceMic.muteCalls)
        assertEquals(
            DictationState.Listening(partialText = "", voiceMicTemporarilyMuted = true),
            controller.state.value,
        )

        client.activeCallback?.onResults("Testing dictation")
        assertFalse("Spatial voice mic must be restored after dictation result", voiceMic.muted)
        assertEquals(listOf(true, false), voiceMic.muteCalls)
    }

    @Test
    fun liveSpatialVoiceMicIsRestoredOnErrorAndStartFailure() {
        val client = FakeSpeechRecognizerClient()
        val voiceMic = FakeVoiceMicCoordinator(sessionActive = true, muted = false)
        val controller = ChatVoiceDictationController(
            clientFactory = { client },
            voiceMicCoordinator = voiceMic,
        )

        controller.startListening()
        assertTrue(voiceMic.muted)
        client.activeCallback?.onError(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertFalse("Voice mic must be restored on recognition error", voiceMic.muted)

        client.throwOnStart = true
        controller.startListening()
        assertTrue(controller.state.value is DictationState.Error)
        assertFalse("Voice mic must be restored if startListening throws", voiceMic.muted)
    }

    @Test
    fun alreadyMutedOrDisconnectedSpatialVoiceIsNotUnmutedAfterDictation() {
        val client = FakeSpeechRecognizerClient()
        val mutedVoiceMic = FakeVoiceMicCoordinator(sessionActive = true, muted = true)
        val controller = ChatVoiceDictationController(
            clientFactory = { client },
            voiceMicCoordinator = mutedVoiceMic,
        )

        controller.startListening()
        assertEquals(emptyList<Boolean>(), mutedVoiceMic.muteCalls)
        assertEquals(
            DictationState.Listening(partialText = "", voiceMicTemporarilyMuted = false),
            controller.state.value,
        )

        client.activeCallback?.onResults("Done")
        assertTrue("Already-muted voice mic must remain muted", mutedVoiceMic.muted)
        assertEquals(emptyList<Boolean>(), mutedVoiceMic.muteCalls)
    }

    @Test
    fun voiceMicNotUnmutedIfVoiceSessionDisconnectedMidDictation() {
        val client = FakeSpeechRecognizerClient()
        val voiceMic = FakeVoiceMicCoordinator(sessionActive = true, muted = false)
        val controller = ChatVoiceDictationController(
            clientFactory = { client },
            voiceMicCoordinator = voiceMic,
        )

        controller.startListening()
        assertEquals(listOf(true), voiceMic.muteCalls)

        // Spatial voice session disconnects while user is dictating
        voiceMic.sessionActive = false
        client.activeCallback?.onResults("Finished after disconnect")

        // Must NOT attempt to unmute a disconnected voice session
        assertEquals(listOf(true), voiceMic.muteCalls)
    }

    @Test
    fun lifecycleOnStopCancelsAndRestoresVoiceMicAndOnDestroyReleasesClient() {
        val client = FakeSpeechRecognizerClient()
        val voiceMic = FakeVoiceMicCoordinator(sessionActive = true, muted = false)
        val controller = ChatVoiceDictationController(
            clientFactory = { client },
            voiceMicCoordinator = voiceMic,
        )
        val owner = StubLifecycleOwner()

        controller.startListening()
        assertTrue(voiceMic.muted)

        controller.onStop(owner)
        assertEquals(DictationState.Idle, controller.state.value)
        assertEquals(1, client.cancelCalls)
        assertFalse("Lifecycle onStop must restore temporarily muted voice mic", voiceMic.muted)

        controller.onDestroy(owner)
        assertEquals(1, client.destroyCalls)
    }

    @Test
    fun lateCallbacksAfterCancelAreIgnoredAndKeepStateIdle() {
        val client = FakeSpeechRecognizerClient()
        val controller = ChatVoiceDictationController(clientFactory = { client })

        controller.startListening()
        controller.cancel()
        assertEquals(DictationState.Idle, controller.state.value)

        client.activeCallback?.onReadyForSpeech()
        assertEquals("Late onReadyForSpeech after cancel must stay Idle", DictationState.Idle, controller.state.value)

        client.activeCallback?.onPartialResults("stale partial")
        assertEquals("Late onPartialResults after cancel must stay Idle", DictationState.Idle, controller.state.value)

        client.activeCallback?.onResults("stale final transcript")
        assertEquals("Late onResults after cancel must stay Idle", DictationState.Idle, controller.state.value)

        client.activeCallback?.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals("Late onError after cancel must stay Idle", DictationState.Idle, controller.state.value)

        client.activeCallback?.onError(SpeechRecognizer.ERROR_CLIENT)
        assertEquals("Late ERROR_CLIENT after cancel must stay Idle", DictationState.Idle, controller.state.value)
    }

    @Test
    fun trailingErrorOrCallbacksAfterOnResultsDoNotClobberCompletedResult() {
        val client = FakeSpeechRecognizerClient()
        val controller = ChatVoiceDictationController(clientFactory = { client })

        controller.startListening()
        client.activeCallback?.onResults("Hello world")
        val completed = controller.state.value as DictationState.Result
        assertEquals("Hello world", completed.finalText)

        client.activeCallback?.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(
            "Trailing onError after onResults must not clobber completed Result",
            completed,
            controller.state.value,
        )

        client.activeCallback?.onReadyForSpeech()
        assertEquals(completed, controller.state.value)

        client.activeCallback?.onResults("Duplicate transcript")
        assertEquals(
            "Duplicate onResults after completion must be ignored",
            completed,
            controller.state.value,
        )
    }

    @Test
    fun secondStopListeningEscalatesToCancelAndResetsForNextSession() {
        val client = FakeSpeechRecognizerClient()
        val voiceMic = FakeVoiceMicCoordinator(sessionActive = true, muted = false)
        val controller = ChatVoiceDictationController(
            clientFactory = { client },
            voiceMicCoordinator = voiceMic,
        )

        controller.startListening()
        assertTrue(voiceMic.muted)

        // First stopListening delegates to recognizer
        controller.stopListening()
        assertEquals(1, client.stopCalls)
        assertEquals(0, client.cancelCalls)
        assertTrue(controller.state.value is DictationState.Listening)

        // Second stopListening while still listening escalates to cancel()
        controller.stopListening()
        assertEquals(1, client.stopCalls)
        assertEquals(1, client.cancelCalls)
        assertEquals(DictationState.Idle, controller.state.value)
        assertFalse("Escalated cancel must restore temporarily muted voice mic", voiceMic.muted)

        // Subsequent session starts with stopRequested reset, so first stop delegates cleanly again
        controller.startListening()
        controller.stopListening()
        assertEquals(2, client.stopCalls)
        assertEquals(1, client.cancelCalls)
        assertTrue(controller.state.value is DictationState.Listening)

        client.activeCallback?.onResults("Completed after stop")
        assertTrue(controller.state.value is DictationState.Result)
    }
}
