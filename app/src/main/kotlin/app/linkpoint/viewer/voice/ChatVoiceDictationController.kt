package app.linkpoint.viewer.voice

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.linkpoint.core.voice.VoiceController
import app.linkpoint.core.voice.VoiceSessionState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/**
 * UI-observable state machine for push-to-dictate voice input in [app.linkpoint.viewer.ui.WorldChatBar].
 */
sealed class DictationState {
    data object Idle : DictationState()

    data class Listening(
        val partialText: String = "",
        val voiceMicTemporarilyMuted: Boolean = false,
    ) : DictationState()

    data class Result(
        val finalText: String,
        val sequence: Long,
    ) : DictationState()

    data class Error(
        val errorCode: Int,
        val message: String,
        val recoverable: Boolean = true,
        val sequence: Long = 0L,
    ) : DictationState()
}

/**
 * Callback bridge receiving speech recognition lifecycle events from a [SpeechRecognizerClient].
 */
interface SpeechRecognitionCallback {
    fun onReadyForSpeech()
    fun onPartialResults(text: String)
    fun onResults(text: String)
    fun onError(errorCode: Int)
}

/**
 * Minimal abstraction over Android's [SpeechRecognizer] so [ChatVoiceDictationController]
 * can be exhaustively unit tested on the JVM.
 */
interface SpeechRecognizerClient {
    fun setCallback(callback: SpeechRecognitionCallback?)
    fun startListening(languageTag: String? = null)
    fun stopListening()
    fun cancel()
    fun destroy()
}

/**
 * Coordinates Linkpoint's Second Life spatial voice microphone with Android speech dictation
 * so an active unmuted voice call does not fight for the microphone or broadcast dictated chat.
 */
interface VoiceMicCoordinator {
    /** Returns `true` when spatial voice is actively connected/connecting and unmuted. */
    fun isVoiceMicLive(): Boolean

    /** Returns `true` when spatial voice is currently connected or connecting. */
    fun isVoiceSessionActive(): Boolean

    /** Mutes or unmutes the spatial voice microphone. */
    fun setVoiceMicMuted(muted: Boolean)
}

/**
 * Default [VoiceMicCoordinator] backed by [VoiceController].
 */
class VoiceControllerMicCoordinator(
    private val voice: VoiceController,
) : VoiceMicCoordinator {
    override fun isVoiceSessionActive(): Boolean {
        val state = voice.state.value
        return state == VoiceSessionState.CONNECTED || state == VoiceSessionState.CONNECTING
    }

    override fun isVoiceMicLive(): Boolean = isVoiceSessionActive() && !voice.microphoneMuted.value

    override fun setVoiceMicMuted(muted: Boolean) {
        voice.setMicrophoneMuted(muted)
    }
}

/**
 * Android [SpeechRecognizer] client preferring on-device recognition on API 31+ with
 * automatic fallback to the standard system recognizer.
 */
class AndroidSpeechRecognizerClient(
    private val context: Context,
) : SpeechRecognizerClient {
    private val appContext = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private var callback: SpeechRecognitionCallback? = null

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {
            callback?.onReadyForSpeech()
        }

        override fun onBeginningOfSpeech() = Unit

        override fun onRmsChanged(rmsdB: Float) = Unit

        override fun onBufferReceived(buffer: ByteArray?) = Unit

        override fun onEndOfSpeech() = Unit

        override fun onError(error: Int) {
            callback?.onError(error)
        }

        override fun onResults(results: Bundle?) {
            val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val best = matches?.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            if (best.isNotEmpty()) {
                callback?.onResults(best)
            } else {
                callback?.onError(SpeechRecognizer.ERROR_NO_MATCH)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
            val best = matches?.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
            if (best.isNotEmpty()) {
                callback?.onPartialResults(best)
            }
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    override fun setCallback(callback: SpeechRecognitionCallback?) {
        this.callback = callback
    }

    override fun startListening(languageTag: String?) {
        val active = ensureRecognizer()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            val locale = languageTag?.takeIf { it.isNotBlank() } ?: Locale.getDefault().toLanguageTag()
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale)
        }
        active.startListening(intent)
    }

    override fun stopListening() {
        recognizer?.stopListening()
    }

    override fun cancel() {
        recognizer?.cancel()
    }

    override fun destroy() {
        val current = recognizer
        recognizer = null
        if (current != null) {
            try {
                current.cancel()
            } catch (_: RuntimeException) {
            }
            try {
                current.destroy()
            } catch (_: RuntimeException) {
            }
        }
    }

    private fun ensureRecognizer(): SpeechRecognizer {
        recognizer?.let { return it }
        val created = createPlatformRecognizer(appContext)
        created.setRecognitionListener(recognitionListener)
        recognizer = created
        return created
    }

    companion object {
        fun isRecognitionAvailable(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val onDevice = try {
                    SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
                } catch (_: RuntimeException) {
                    false
                }
                if (onDevice) return true
            }
            return try {
                SpeechRecognizer.isRecognitionAvailable(context)
            } catch (_: RuntimeException) {
                false
            }
        }

        private fun createPlatformRecognizer(context: Context): SpeechRecognizer {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val onDeviceAvailable = try {
                    SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
                } catch (_: RuntimeException) {
                    false
                }
                if (onDeviceAvailable) {
                    val onDevice = try {
                        SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                    } catch (_: RuntimeException) {
                        null
                    }
                    if (onDevice != null) return onDevice
                }
            }
            return SpeechRecognizer.createSpeechRecognizer(context)
        }
    }
}

/**
 * Lifecycle-aware controller managing push-to-dictate speech recognition for local chat.
 *
 * Streams live partial transcripts into [state], temporarily mutes active Second Life spatial
 * voice when unmuted before dictation starts, and restores the prior voice mic state whenever
 * dictation completes, errors, is cancelled, or the host lifecycle stops/destroys.
 */
class ChatVoiceDictationController(
    private val clientFactory: () -> SpeechRecognizerClient,
    private val voiceMicCoordinator: VoiceMicCoordinator? = null,
) : DefaultLifecycleObserver {

    constructor(
        context: Context,
        voiceController: VoiceController? = null,
    ) : this(
        clientFactory = { AndroidSpeechRecognizerClient(context) },
        voiceMicCoordinator = voiceController?.let { VoiceControllerMicCoordinator(it) },
    )

    private val _state = MutableStateFlow<DictationState>(DictationState.Idle)
    val state: StateFlow<DictationState> = _state.asStateFlow()

    private var client: SpeechRecognizerClient? = null
    private var voiceMicTemporarilyMuted = false
    private var stopRequested = false
    private var sequenceCounter = 0L

    private val callback = object : SpeechRecognitionCallback {
        override fun onReadyForSpeech() {
            if (_state.value !is DictationState.Listening) return
        }

        override fun onPartialResults(text: String) {
            if (_state.value !is DictationState.Listening) return
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return
            _state.value = DictationState.Listening(
                partialText = trimmed,
                voiceMicTemporarilyMuted = voiceMicTemporarilyMuted,
            )
        }

        override fun onResults(text: String) {
            if (_state.value !is DictationState.Listening) return
            stopRequested = false
            restoreVoiceMicIfNeeded()
            val trimmed = text.trim()
            if (trimmed.isEmpty()) {
                _state.value = DictationState.Error(
                    errorCode = SpeechRecognizer.ERROR_NO_MATCH,
                    message = mapErrorMessage(SpeechRecognizer.ERROR_NO_MATCH),
                    recoverable = true,
                    sequence = ++sequenceCounter,
                )
                return
            }
            _state.value = DictationState.Result(
                finalText = trimmed,
                sequence = ++sequenceCounter,
            )
        }

        override fun onError(errorCode: Int) {
            if (_state.value !is DictationState.Listening) return
            stopRequested = false
            restoreVoiceMicIfNeeded()
            _state.value = DictationState.Error(
                errorCode = errorCode,
                message = mapErrorMessage(errorCode),
                recoverable = errorCode != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
                sequence = ++sequenceCounter,
            )
        }
    }

    /** Begins listening for speech, temporarily muting live spatial voice if needed. */
    fun startListening(languageTag: String? = null) {
        if (_state.value is DictationState.Listening) return
        stopRequested = false

        if (voiceMicCoordinator?.isVoiceMicLive() == true) {
            voiceMicCoordinator.setVoiceMicMuted(true)
            voiceMicTemporarilyMuted = true
        } else {
            voiceMicTemporarilyMuted = false
        }

        _state.value = DictationState.Listening(
            partialText = "",
            voiceMicTemporarilyMuted = voiceMicTemporarilyMuted,
        )

        try {
            val activeClient = ensureClient()
            activeClient.startListening(languageTag)
        } catch (_: RuntimeException) {
            restoreVoiceMicIfNeeded()
            _state.value = DictationState.Error(
                errorCode = SpeechRecognizer.ERROR_CLIENT,
                message = mapErrorMessage(SpeechRecognizer.ERROR_CLIENT),
                recoverable = true,
                sequence = ++sequenceCounter,
            )
        }
    }

    /**
     * Signals the recognizer to finish capturing audio and emit any final transcript.
     * If no speech has been captured yet, the recognizer will deliver either a result or an error.
     * A second call while still listening escalates to [cancel] in case the service is unresponsive.
     */
    fun stopListening() {
        if (_state.value !is DictationState.Listening) return
        if (stopRequested) {
            cancel()
            return
        }
        stopRequested = true
        try {
            client?.stopListening()
        } catch (_: RuntimeException) {
            cancel()
        }
    }

    /** Immediately aborts any active dictation session and restores spatial voice mic state. */
    fun cancel() {
        val wasListening = _state.value is DictationState.Listening
        stopRequested = false
        _state.value = DictationState.Idle
        restoreVoiceMicIfNeeded()
        if (wasListening) {
            try {
                client?.cancel()
            } catch (_: RuntimeException) {
            }
        }
    }

    /** Resets a delivered [DictationState.Result] or [DictationState.Error] back to [DictationState.Idle]. */
    fun acknowledgeOutcome() {
        if (_state.value is DictationState.Result || _state.value is DictationState.Error) {
            _state.value = DictationState.Idle
        }
    }

    /** Releases the underlying [SpeechRecognizerClient] and restores any muted voice state. */
    fun release() {
        stopRequested = false
        _state.value = DictationState.Idle
        restoreVoiceMicIfNeeded()
        val active = client
        client = null
        if (active != null) {
            active.setCallback(null)
            try {
                active.destroy()
            } catch (_: RuntimeException) {
            }
        }
    }

    override fun onStop(owner: LifecycleOwner) {
        cancel()
    }

    override fun onDestroy(owner: LifecycleOwner) {
        release()
    }

    private fun ensureClient(): SpeechRecognizerClient {
        client?.let { return it }
        val created = clientFactory()
        created.setCallback(callback)
        client = created
        return created
    }

    private fun restoreVoiceMicIfNeeded() {
        if (!voiceMicTemporarilyMuted) return
        voiceMicTemporarilyMuted = false
        val coordinator = voiceMicCoordinator ?: return
        if (coordinator.isVoiceSessionActive()) {
            coordinator.setVoiceMicMuted(false)
        }
    }

    companion object {
        internal fun mapErrorMessage(errorCode: Int): String = when (errorCode) {
            SpeechRecognizer.ERROR_AUDIO ->
                "Microphone audio error during dictation."

            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                "Microphone permission is required for voice dictation."

            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                "Speech recognition network error. Try again."

            SpeechRecognizer.ERROR_NO_MATCH ->
                "Didn't catch that. Tap the mic to try again."

            SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                "Speech recognizer is busy. Try again in a moment."

            SpeechRecognizer.ERROR_SERVER ->
                "Speech recognition service error. Try again."

            SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                "No speech heard. Tap the mic to try again."

            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            ->
                "Current language is unavailable for speech dictation."

            else ->
                "Voice dictation failed. Tap the mic to try again."
        }
    }
}
