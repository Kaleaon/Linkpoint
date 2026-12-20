package app.linkpoint.viewer.voice

import android.app.NotificationManager
import android.media.AudioManager
import android.speech.SpeechRecognizer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import app.linkpoint.viewer.R
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.audio.MediaFocusState
import app.linkpoint.viewer.audio.SystemAudioPolicyGate
import app.linkpoint.viewer.ui.UiText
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
        assertEquals(UiText.StringResource(R.string.world_world_chat_bar_dictate_error_no_match), err.message)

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

    private class FakePlatformSpeechRecognizer(
        val onDevice: Boolean,
        var throwOnStart: Boolean = false,
        var throwOnCancel: Boolean = false,
        var throwOnDestroy: Boolean = false,
    ) : PlatformSpeechRecognizer {
        var activeListener: SpeechRecognitionCallback? = null
        var lastAssignedNonNullListener: SpeechRecognitionCallback? = null
        val startedLocales = mutableListOf<String>()
        var stopCalls = 0
        var cancelCalls = 0
        var destroyCalls = 0

        override fun setListener(listener: SpeechRecognitionCallback?) {
            this.activeListener = listener
            if (listener != null) {
                lastAssignedNonNullListener = listener
            }
        }

        override fun startListening(languageTag: String) {
            startedLocales += languageTag
            if (throwOnStart) {
                throw IllegalStateException("Platform recognizer start failed")
            }
        }

        override fun stopListening() {
            stopCalls++
        }

        override fun cancel() {
            cancelCalls++
            if (throwOnCancel) {
                throw IllegalStateException("Platform recognizer cancel failed")
            }
        }

        override fun destroy() {
            destroyCalls++
            if (throwOnDestroy) {
                throw IllegalStateException("Platform recognizer destroy failed")
            }
        }
    }

    private class FakePlatformSpeechRecognizerProvider(
        var onDeviceAvailable: Boolean = true,
        var standardAvailable: Boolean = true,
        var throwOnCreateStandard: Boolean = false,
        var standardThrowOnStart: Boolean = false,
        var onDeviceThrowOnCancel: Boolean = false,
        var onDeviceThrowOnDestroy: Boolean = false,
    ) : PlatformSpeechRecognizerProvider {
        val createdOnDevice = mutableListOf<FakePlatformSpeechRecognizer>()
        val createdStandard = mutableListOf<FakePlatformSpeechRecognizer>()

        override fun isOnDeviceRecognitionAvailable(): Boolean = onDeviceAvailable

        override fun isStandardRecognitionAvailable(): Boolean = standardAvailable

        override fun createOnDeviceRecognizer(): PlatformSpeechRecognizer? {
            if (!onDeviceAvailable) return null
            val instance = FakePlatformSpeechRecognizer(
                onDevice = true,
                throwOnCancel = onDeviceThrowOnCancel,
                throwOnDestroy = onDeviceThrowOnDestroy,
            )
            createdOnDevice += instance
            return instance
        }

        override fun createStandardRecognizer(): PlatformSpeechRecognizer {
            if (throwOnCreateStandard) {
                throw IllegalStateException("Standard recognizer creation failed")
            }
            val instance = FakePlatformSpeechRecognizer(
                onDevice = false,
                throwOnStart = standardThrowOnStart,
            )
            createdStandard += instance
            return instance
        }
    }

    private class RecordingSpeechRecognitionCallback : SpeechRecognitionCallback {
        var readyCount = 0
        val partials = mutableListOf<String>()
        val results = mutableListOf<String>()
        val errors = mutableListOf<Int>()

        override fun onReadyForSpeech() {
            readyCount++
        }

        override fun onPartialResults(text: String) {
            partials += text
        }

        override fun onResults(text: String) {
            results += text
        }

        override fun onError(errorCode: Int) {
            errors += errorCode
        }
    }

    @Test
    fun onDeviceLanguageNotSupportedDestroysRecognizerAndFallsBackToStandard() {
        val provider = FakePlatformSpeechRecognizerProvider()
        val client = AndroidSpeechRecognizerClient(
            provider = provider,
            defaultLocaleTagProvider = { "ja-JP" },
        )
        val callback = RecordingSpeechRecognitionCallback()
        client.setCallback(callback)

        client.startListening()
        assertEquals(1, provider.createdOnDevice.size)
        assertEquals(0, provider.createdStandard.size)
        val onDevice = provider.createdOnDevice.single()
        assertEquals(listOf("ja-JP"), onDevice.startedLocales)

        // On-device recognizer fails with ERROR_LANGUAGE_NOT_SUPPORTED
        onDevice.activeListener?.onError(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)

        assertEquals(1, onDevice.cancelCalls)
        assertEquals(1, onDevice.destroyCalls)
        assertEquals(null, onDevice.activeListener)
        assertEquals(1, provider.createdStandard.size)
        assertTrue("Language error must be absorbed when fallback starts", callback.errors.isEmpty())

        val standard = provider.createdStandard.single()
        assertEquals(listOf("ja-JP"), standard.startedLocales)

        // Standard recognizer succeeds
        standard.activeListener?.onReadyForSpeech()
        standard.activeListener?.onPartialResults("Kon")
        standard.activeListener?.onResults("Konnichiwa")

        assertEquals(1, callback.readyCount)
        assertEquals(listOf("Kon"), callback.partials)
        assertEquals(listOf("Konnichiwa"), callback.results)
        assertTrue(callback.errors.isEmpty())
    }

    @Test
    fun onDeviceLanguageUnavailableFallsBackEvenWhenTeardownThrows() {
        val provider = FakePlatformSpeechRecognizerProvider(
            onDeviceThrowOnCancel = true,
            onDeviceThrowOnDestroy = true,
        )
        val client = AndroidSpeechRecognizerClient(
            provider = provider,
            defaultLocaleTagProvider = { "ko-KR" },
        )
        val callback = RecordingSpeechRecognitionCallback()
        client.setCallback(callback)

        client.startListening()
        val onDevice = provider.createdOnDevice.single()
        assertEquals(listOf("ko-KR"), onDevice.startedLocales)

        onDevice.activeListener?.onError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)

        assertEquals(1, onDevice.cancelCalls)
        assertEquals(1, onDevice.destroyCalls)
        assertEquals(1, provider.createdStandard.size)
        val standard = provider.createdStandard.single()
        assertEquals(listOf("ko-KR"), standard.startedLocales)

        standard.activeListener?.onResults("Annyeong")
        assertEquals(listOf("Annyeong"), callback.results)
        assertTrue(callback.errors.isEmpty())
    }

    @Test
    fun onDeviceLanguageUnavailableFallsBackAndSkipsOnDeviceOnSubsequentStarts() {
        val provider = FakePlatformSpeechRecognizerProvider()
        val client = AndroidSpeechRecognizerClient(
            provider = provider,
            defaultLocaleTagProvider = { "ko-KR" },
        )
        val callback = RecordingSpeechRecognitionCallback()
        client.setCallback(callback)

        client.startListening("ko-KR")
        val onDevice = provider.createdOnDevice.single()
        onDevice.activeListener?.onError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)

        assertEquals(1, onDevice.destroyCalls)
        assertEquals(1, provider.createdStandard.size)
        val standard = provider.createdStandard.single()
        standard.activeListener?.onResults("Annyeong")
        assertEquals(listOf("Annyeong"), callback.results)

        // Subsequent startListening for the same locale reuses standard recognizer
        client.startListening("ko-KR")
        assertEquals(1, provider.createdOnDevice.size)
        assertEquals(1, provider.createdStandard.size)
        assertEquals(listOf("ko-KR", "ko-KR"), standard.startedLocales)

        // Even after destroy(), the known-failing locale skips on-device recognizer
        client.destroy()
        assertEquals(1, standard.destroyCalls)

        client.startListening("ko-KR")
        assertEquals(1, provider.createdOnDevice.size)
        assertEquals(2, provider.createdStandard.size)
        assertEquals(listOf("ko-KR"), provider.createdStandard[1].startedLocales)

        // Switching from a working on-device locale to a known-failing locale replaces on-device with standard
        client.destroy()
        client.startListening("en-US")
        assertEquals(2, provider.createdOnDevice.size)
        val enOnDevice = provider.createdOnDevice[1]
        enOnDevice.activeListener?.onResults("Hello")

        client.startListening("ko-KR")
        assertEquals(1, enOnDevice.destroyCalls)
        assertEquals(3, provider.createdStandard.size)
        assertEquals(listOf("ko-KR"), provider.createdStandard[2].startedLocales)
    }

    @Test
    fun fallbackRetryIsBoundedToSingleAttemptWhenStandardAlsoFails() {
        val provider = FakePlatformSpeechRecognizerProvider()
        val client = AndroidSpeechRecognizerClient(
            provider = provider,
            defaultLocaleTagProvider = { "ar-SA" },
        )
        val callback = RecordingSpeechRecognitionCallback()
        client.setCallback(callback)

        client.startListening("ar-SA")
        val onDevice = provider.createdOnDevice.single()
        onDevice.activeListener?.onError(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)

        assertEquals(1, provider.createdStandard.size)
        val standard = provider.createdStandard.single()
        assertEquals(listOf("ar-SA"), standard.startedLocales)

        // Standard recognizer also fails with a language error: must forward directly, no retry loop
        standard.activeListener?.onError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)

        assertEquals(1, provider.createdOnDevice.size)
        assertEquals(1, provider.createdStandard.size)
        assertEquals(listOf("ar-SA"), standard.startedLocales)
        assertEquals(listOf(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE), callback.errors)
    }

    @Test
    fun languageErrorForwardsWhenStandardRecognitionUnavailable() {
        val provider = FakePlatformSpeechRecognizerProvider(
            onDeviceAvailable = true,
            standardAvailable = false,
        )
        val client = AndroidSpeechRecognizerClient(
            provider = provider,
            defaultLocaleTagProvider = { "zh-CN" },
        )
        val callback = RecordingSpeechRecognitionCallback()
        client.setCallback(callback)

        client.startListening("zh-CN")
        val onDevice = provider.createdOnDevice.single()
        onDevice.activeListener?.onError(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)

        assertEquals(1, onDevice.cancelCalls)
        assertEquals(1, onDevice.destroyCalls)
        assertEquals(0, provider.createdStandard.size)
        assertEquals(listOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED), callback.errors)
    }

    @Test
    fun languageErrorForwardsWhenStandardCreationOrStartThrows() {
        val createFailProvider = FakePlatformSpeechRecognizerProvider(throwOnCreateStandard = true)
        val createFailClient = AndroidSpeechRecognizerClient(
            provider = createFailProvider,
            defaultLocaleTagProvider = { "fr-FR" },
        )
        val createFailCallback = RecordingSpeechRecognitionCallback()
        createFailClient.setCallback(createFailCallback)

        createFailClient.startListening("fr-FR")
        createFailProvider.createdOnDevice.single().activeListener?.onError(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)

        assertEquals(1, createFailProvider.createdOnDevice.single().destroyCalls)
        assertEquals(0, createFailProvider.createdStandard.size)
        assertEquals(listOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED), createFailCallback.errors)

        val startFailProvider = FakePlatformSpeechRecognizerProvider(standardThrowOnStart = true)
        val startFailClient = AndroidSpeechRecognizerClient(
            provider = startFailProvider,
            defaultLocaleTagProvider = { "de-DE" },
        )
        val startFailCallback = RecordingSpeechRecognitionCallback()
        startFailClient.setCallback(startFailCallback)

        startFailClient.startListening("de-DE")
        startFailProvider.createdOnDevice.single().activeListener?.onError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)

        assertEquals(1, startFailProvider.createdOnDevice.single().destroyCalls)
        assertEquals(1, startFailProvider.createdStandard.size)
        assertEquals(1, startFailProvider.createdStandard.single().destroyCalls)
        assertEquals(listOf(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE), startFailCallback.errors)
    }

    @Test
    fun nonLanguageErrorsPassThroughWithoutSwitchingRecognizer() {
        val provider = FakePlatformSpeechRecognizerProvider()
        val client = AndroidSpeechRecognizerClient(
            provider = provider,
            defaultLocaleTagProvider = { "en-US" },
        )
        val callback = RecordingSpeechRecognitionCallback()
        client.setCallback(callback)

        client.startListening("en-US")
        val onDevice = provider.createdOnDevice.single()
        onDevice.activeListener?.onError(SpeechRecognizer.ERROR_NO_MATCH)

        assertEquals(0, onDevice.destroyCalls)
        assertEquals(0, provider.createdStandard.size)
        assertEquals(listOf(SpeechRecognizer.ERROR_NO_MATCH), callback.errors)

        client.startListening("en-US")
        onDevice.activeListener?.onError(SpeechRecognizer.ERROR_NETWORK)
        assertEquals(0, onDevice.destroyCalls)
        assertEquals(0, provider.createdStandard.size)
        assertEquals(listOf(SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_NETWORK), callback.errors)
    }

    @Test
    fun lateCallbacksFromDestroyedOnDeviceRecognizerAreIgnored() {
        val provider = FakePlatformSpeechRecognizerProvider()
        val client = AndroidSpeechRecognizerClient(
            provider = provider,
            defaultLocaleTagProvider = { "es-ES" },
        )
        val callback = RecordingSpeechRecognitionCallback()
        client.setCallback(callback)

        client.startListening("es-ES")
        val onDevice = provider.createdOnDevice.single()
        val staleListener = onDevice.lastAssignedNonNullListener!!
        staleListener.onError(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)

        // Late events from the destroyed on-device recognizer must be ignored
        staleListener.onReadyForSpeech()
        staleListener.onPartialResults("stale partial")
        staleListener.onResults("stale result")
        staleListener.onError(SpeechRecognizer.ERROR_CLIENT)

        assertEquals(0, callback.readyCount)
        assertTrue(callback.partials.isEmpty())
        assertTrue(callback.results.isEmpty())
        assertTrue(callback.errors.isEmpty())

        // Standard recognizer continues cleanly
        val standard = provider.createdStandard.single()
        standard.activeListener?.onResults("Hola mundo")
        assertEquals(listOf("Hola mundo"), callback.results)
    }

    @Test
    fun cancelAndDestroyResetActiveStateSoLateLanguageErrorsDoNotRestartFallback() {
        val provider = FakePlatformSpeechRecognizerProvider()
        val client = AndroidSpeechRecognizerClient(
            provider = provider,
            defaultLocaleTagProvider = { "pt-BR" },
        )
        val callback = RecordingSpeechRecognitionCallback()
        client.setCallback(callback)

        client.startListening("pt-BR")
        val onDevice = provider.createdOnDevice.single()
        val onDeviceListener = onDevice.lastAssignedNonNullListener!!
        client.cancel()
        assertEquals(1, onDevice.cancelCalls)

        // Late language error after cancel must NOT trigger fallback standard recognizer
        onDeviceListener.onError(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)
        assertEquals(0, provider.createdStandard.size)
        assertEquals(listOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED), callback.errors)

        // Destroy ignores any further late callbacks
        client.destroy()
        assertEquals(1, onDevice.destroyCalls)
        onDeviceListener.onReadyForSpeech()
        onDeviceListener.onPartialResults("after destroy")
        onDeviceListener.onResults("after destroy")
        onDeviceListener.onError(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        assertEquals(0, callback.readyCount)
        assertTrue(callback.partials.isEmpty())
        assertTrue(callback.results.isEmpty())
        assertEquals(0, provider.createdStandard.size)
        assertEquals(listOf(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED), callback.errors)
    }

    @Test
    fun controllerPreservesListeningAndMutedVoiceMicAcrossSeamlessFallback() {
        val provider = FakePlatformSpeechRecognizerProvider()
        val voiceMic = FakeVoiceMicCoordinator(sessionActive = true, muted = false)
        val controller = ChatVoiceDictationController(
            clientFactory = {
                AndroidSpeechRecognizerClient(
                    provider = provider,
                    defaultLocaleTagProvider = { "ja-JP" },
                )
            },
            voiceMicCoordinator = voiceMic,
        )

        controller.startListening()
        assertTrue(controller.state.value is DictationState.Listening)
        assertTrue("Spatial voice mic must be muted during dictation", voiceMic.muted)

        // Trigger on-device language error -> seamless fallback to standard recognizer
        provider.createdOnDevice.single().activeListener?.onError(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)
        assertTrue(
            "Controller must remain Listening across seamless fallback",
            controller.state.value is DictationState.Listening,
        )
        assertTrue("Spatial voice mic must remain muted across fallback", voiceMic.muted)

        // Standard recognizer delivers final transcript
        provider.createdStandard.single().activeListener?.onResults("Hello from fallback")
        val result = controller.state.value as DictationState.Result
        assertEquals("Hello from fallback", result.finalText)
        assertFalse("Spatial voice mic must be restored once fallback completes", voiceMic.muted)
    }

    @Test
    fun onListeningStateChangedNotifiesImmediatelyOnStartAndResetsOnResultErrorCancelAndRelease() {
        val client = FakeSpeechRecognizerClient()
        val listeningTransitions = mutableListOf<Boolean>()
        val controller = ChatVoiceDictationController(
            clientFactory = { client },
            onListeningStateChanged = { listeningTransitions += it },
        )

        controller.startListening()
        assertEquals(listOf(true), listeningTransitions)

        client.activeCallback?.onResults("done")
        assertEquals(listOf(true, false), listeningTransitions)

        controller.startListening()
        client.activeCallback?.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertEquals(listOf(true, false, true, false), listeningTransitions)

        controller.startListening()
        controller.cancel()
        assertEquals(listOf(true, false, true, false, true, false), listeningTransitions)

        controller.startListening()
        controller.release()
        assertEquals(listOf(true, false, true, false, true, false, true, false), listeningTransitions)
    }

    private class FakeAudioBridge :
        AppAudioFocusCoordinator.FocusBridge,
        SystemAudioPolicyGate.PolicyBridge {
        var currentAudioMode: Int = AudioManager.MODE_NORMAL
        var nextDictationFocusResult: Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        var dictationRequestCount: Int = 0
        var dictationAbandonCount: Int = 0
        val activeDictationTokens = LinkedHashMap<Long, (Int) -> Unit>()

        override fun getAudioMode(): Int = currentAudioMode
        override fun getRingerMode(): Int = AudioManager.RINGER_MODE_NORMAL
        override fun getCurrentInterruptionFilter(): Int = NotificationManager.INTERRUPTION_FILTER_ALL
        override fun isSoundEffectsEnabled(): Boolean = true

        override fun requestVoiceFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        override fun abandonVoiceFocus(token: Long) = Unit

        override fun requestDictationFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int {
            dictationRequestCount++
            if (nextDictationFocusResult == AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeDictationTokens.put(token, onFocusChange)
            }
            return nextDictationFocusResult
        }

        override fun abandonDictationFocus(token: Long) {
            if (activeDictationTokens.remove(token) != null) {
                dictationAbandonCount++
            }
        }

        override fun requestMediaFocus(
            token: Long,
            onFocusChange: (Int) -> Unit,
        ): Int = AudioManager.AUDIOFOCUS_REQUEST_GRANTED

        override fun abandonMediaFocus(token: Long) = Unit

        fun dispatchDictationFocusChange(change: Int) {
            activeDictationTokens.values.lastOrNull()?.invoke(change)
        }
    }

    @Test
    fun startListeningRejectsActiveOsCallWithoutMutingVoiceOrRequestingFocus() {
        val bridge = FakeAudioBridge().apply { currentAudioMode = AudioManager.MODE_IN_CALL }
        val focusCoordinator = AppAudioFocusCoordinator(bridge)
        val policyGate = SystemAudioPolicyGate(bridge)
        val client = FakeSpeechRecognizerClient()
        val voiceMic = FakeVoiceMicCoordinator(sessionActive = true, muted = false)
        val controller = ChatVoiceDictationController(
            clientFactory = { client },
            voiceMicCoordinator = voiceMic,
            audioFocusCoordinator = focusCoordinator,
            systemAudioPolicyGate = policyGate,
        )

        controller.startListening()

        val err = controller.state.value as DictationState.Error
        assertTrue(err.recoverable)
        assertEquals(UiText.DynamicString(ChatVoiceDictationController.CALL_ACTIVE_ERROR_MESSAGE), err.message)
        assertEquals(0, client.startCalls)
        assertEquals(0, bridge.dictationRequestCount)
        assertFalse(focusCoordinator.isDictationFocusActive)
        assertFalse("Spatial voice mic must not be left muted", voiceMic.muted)
        assertTrue(voiceMic.muteCalls.isEmpty())
    }

    @Test
    fun startListeningRejectsDeniedDictationFocusWithoutMutingVoiceOrStartingClient() {
        val bridge = FakeAudioBridge().apply {
            nextDictationFocusResult = AudioManager.AUDIOFOCUS_REQUEST_FAILED
        }
        val focusCoordinator = AppAudioFocusCoordinator(bridge)
        val policyGate = SystemAudioPolicyGate(bridge)
        val client = FakeSpeechRecognizerClient()
        val voiceMic = FakeVoiceMicCoordinator(sessionActive = true, muted = false)
        val controller = ChatVoiceDictationController(
            clientFactory = { client },
            voiceMicCoordinator = voiceMic,
            audioFocusCoordinator = focusCoordinator,
            systemAudioPolicyGate = policyGate,
        )

        controller.startListening()

        val err = controller.state.value as DictationState.Error
        assertTrue(err.recoverable)
        assertEquals(UiText.DynamicString(ChatVoiceDictationController.FOCUS_DENIED_ERROR_MESSAGE), err.message)
        assertEquals(0, client.startCalls)
        assertEquals(1, bridge.dictationRequestCount)
        assertFalse(focusCoordinator.isDictationFocusActive)
        assertFalse("Spatial voice mic must not be left muted", voiceMic.muted)
        assertTrue(voiceMic.muteCalls.isEmpty())
    }

    @Test
    fun dictationAbandonsFocusOnEveryExitPathAndRestoresParcelMedia() {
        val bridge = FakeAudioBridge()
        val focusCoordinator = AppAudioFocusCoordinator(bridge)
        val policyGate = SystemAudioPolicyGate(bridge)
        val client = FakeSpeechRecognizerClient()
        val owner = StubLifecycleOwner()
        val controller = ChatVoiceDictationController(
            clientFactory = { client },
            audioFocusCoordinator = focusCoordinator,
            systemAudioPolicyGate = policyGate,
        )

        assertEquals(MediaFocusState.GAINED, focusCoordinator.setMediaPlaybackWanted(true))

        // 1. onResults
        controller.startListening()
        assertTrue(focusCoordinator.isDictationFocusActive)
        assertEquals(MediaFocusState.PAUSED, focusCoordinator.mediaFocusState.value)
        client.activeCallback?.onResults("hello")
        assertFalse(focusCoordinator.isDictationFocusActive)
        assertEquals(MediaFocusState.GAINED, focusCoordinator.mediaFocusState.value)

        // 2. onError
        controller.startListening()
        assertTrue(focusCoordinator.isDictationFocusActive)
        client.activeCallback?.onError(SpeechRecognizer.ERROR_NO_MATCH)
        assertFalse(focusCoordinator.isDictationFocusActive)
        assertEquals(MediaFocusState.GAINED, focusCoordinator.mediaFocusState.value)

        // 3. cancel
        controller.startListening()
        assertTrue(focusCoordinator.isDictationFocusActive)
        controller.cancel()
        assertFalse(focusCoordinator.isDictationFocusActive)
        assertEquals(MediaFocusState.GAINED, focusCoordinator.mediaFocusState.value)

        // 4. onStop
        controller.startListening()
        assertTrue(focusCoordinator.isDictationFocusActive)
        controller.onStop(owner)
        assertFalse(focusCoordinator.isDictationFocusActive)
        assertEquals(MediaFocusState.GAINED, focusCoordinator.mediaFocusState.value)

        // 5. onDestroy / release
        controller.startListening()
        assertTrue(focusCoordinator.isDictationFocusActive)
        controller.onDestroy(owner)
        assertFalse(focusCoordinator.isDictationFocusActive)
        assertEquals(MediaFocusState.GAINED, focusCoordinator.mediaFocusState.value)

        // 6. startListening runtime failure
        client.throwOnStart = true
        controller.startListening()
        assertTrue(controller.state.value is DictationState.Error)
        assertFalse(focusCoordinator.isDictationFocusActive)
        assertEquals(MediaFocusState.GAINED, focusCoordinator.mediaFocusState.value)
        assertEquals(6, bridge.dictationRequestCount)
        assertEquals(6, bridge.dictationAbandonCount)
    }

    @Test
    fun dictationCancelsRecognitionAndRestoresVoiceMicOnPreemptionAndExternalFocusLoss() {
        val bridge = FakeAudioBridge()
        val focusCoordinator = AppAudioFocusCoordinator(bridge)
        val policyGate = SystemAudioPolicyGate(bridge)
        val client = FakeSpeechRecognizerClient()
        val voiceMic = FakeVoiceMicCoordinator(sessionActive = true, muted = false)
        val controller = ChatVoiceDictationController(
            clientFactory = { client },
            voiceMicCoordinator = voiceMic,
            audioFocusCoordinator = focusCoordinator,
            systemAudioPolicyGate = policyGate,
        )

        // Higher-priority ringtone preempts dictation -> cancels recognition and restores voice mic.
        controller.startListening()
        assertTrue(focusCoordinator.isDictationFocusActive)
        assertTrue(voiceMic.muted)
        val ringtoneOwner = Any()
        assertEquals(
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
            focusCoordinator.requestRingtoneFocus(ringtoneOwner) {},
        )
        assertFalse(focusCoordinator.isDictationFocusActive)
        assertEquals(DictationState.Idle, controller.state.value)
        assertEquals(1, client.cancelCalls)
        assertFalse("Spatial voice mic must be restored on preemption", voiceMic.muted)
        focusCoordinator.abandonRingtoneFocus(ringtoneOwner)

        // External permanent AUDIOFOCUS_LOSS cancels recognition and keeps parcel media paused.
        assertEquals(MediaFocusState.GAINED, focusCoordinator.setMediaPlaybackWanted(true))
        controller.startListening()
        assertTrue(focusCoordinator.isDictationFocusActive)
        assertTrue(voiceMic.muted)
        bridge.dispatchDictationFocusChange(AudioManager.AUDIOFOCUS_LOSS)
        assertFalse(focusCoordinator.isDictationFocusActive)
        assertEquals(DictationState.Idle, controller.state.value)
        assertEquals(2, client.cancelCalls)
        assertFalse("Spatial voice mic must be restored on external focus loss", voiceMic.muted)
        assertEquals(MediaFocusState.PAUSED, focusCoordinator.mediaFocusState.value)
    }
}
