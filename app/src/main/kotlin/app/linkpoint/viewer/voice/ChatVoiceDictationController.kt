package app.linkpoint.viewer.voice

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import app.linkpoint.core.voice.VoiceController
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.R
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.audio.SystemAudioPolicyGate
import app.linkpoint.viewer.ui.UiText
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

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
        val message: UiText,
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
 * Internal wrapper over Android's [SpeechRecognizer] so [AndroidSpeechRecognizerClient]
 * fallback and lifecycle behavior can be unit tested on the JVM.
 */
internal interface PlatformSpeechRecognizer {
    fun setListener(listener: SpeechRecognitionCallback?)
    fun startListening(languageTag: String)
    fun stopListening()
    fun cancel()
    fun destroy()
}

/**
 * Internal factory seam for platform on-device and standard [SpeechRecognizer] instances.
 */
internal interface PlatformSpeechRecognizerProvider {
    fun isOnDeviceRecognitionAvailable(): Boolean
    fun isStandardRecognitionAvailable(): Boolean
    fun createOnDeviceRecognizer(): PlatformSpeechRecognizer?
    fun createStandardRecognizer(): PlatformSpeechRecognizer
}

private class AndroidPlatformSpeechRecognizer(
    private val appContext: Context,
    private val speechRecognizer: SpeechRecognizer,
) : PlatformSpeechRecognizer {
    override fun setListener(listener: SpeechRecognitionCallback?) {
        if (listener == null) {
            speechRecognizer.setRecognitionListener(null)
            return
        }
        speechRecognizer.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    listener.onReadyForSpeech()
                }

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) = Unit

                override fun onBufferReceived(buffer: ByteArray?) = Unit

                override fun onEndOfSpeech() = Unit

                override fun onError(error: Int) {
                    listener.onError(error)
                }

                override fun onResults(results: Bundle?) {
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val best = matches?.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                    if (best.isNotEmpty()) {
                        listener.onResults(best)
                    } else {
                        listener.onError(SpeechRecognizer.ERROR_NO_MATCH)
                    }
                }

                override fun onPartialResults(partialResults: Bundle?) {
                    val matches = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val best = matches?.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
                    if (best.isNotEmpty()) {
                        listener.onPartialResults(best)
                    }
                }

                override fun onEvent(eventType: Int, params: Bundle?) = Unit
            },
        )
    }

    override fun startListening(languageTag: String) {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
        }
        speechRecognizer.startListening(intent)
    }

    override fun stopListening() {
        speechRecognizer.stopListening()
    }

    override fun cancel() {
        speechRecognizer.cancel()
    }

    override fun destroy() {
        speechRecognizer.destroy()
    }
}

private class AndroidPlatformSpeechRecognizerProvider(
    private val appContext: Context,
) : PlatformSpeechRecognizerProvider {
    override fun isOnDeviceRecognitionAvailable(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
        return try {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
        } catch (_: RuntimeException) {
            false
        }
    }

    override fun isStandardRecognitionAvailable(): Boolean = try {
        SpeechRecognizer.isRecognitionAvailable(appContext)
    } catch (_: RuntimeException) {
        false
    }

    override fun createOnDeviceRecognizer(): PlatformSpeechRecognizer? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return try {
            AndroidPlatformSpeechRecognizer(
                appContext = appContext,
                speechRecognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext),
            )
        } catch (_: RuntimeException) {
            null
        }
    }

    override fun createStandardRecognizer(): PlatformSpeechRecognizer = AndroidPlatformSpeechRecognizer(
        appContext = appContext,
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(appContext),
    )
}

/**
 * Android [SpeechRecognizer] client preferring on-device recognition on API 31+ with
 * automatic fallback to the standard system recognizer on language availability errors.
 */
class AndroidSpeechRecognizerClient internal constructor(
    private val provider: PlatformSpeechRecognizerProvider,
    private val defaultLocaleTagProvider: () -> String = { Locale.getDefault().toLanguageTag() },
) : SpeechRecognizerClient {
    constructor(context: Context) : this(
        provider = AndroidPlatformSpeechRecognizerProvider(context.applicationContext),
    )

    private var recognizer: PlatformSpeechRecognizer? = null
    private var usingOnDeviceRecognizer = false
    private var activeLocaleTag: String? = null
    private var fallbackRetryAttempted = false
    private val onDeviceUnsupportedLocales = mutableSetOf<String>()
    private var callback: SpeechRecognitionCallback? = null

    private fun createInstanceCallback(instance: PlatformSpeechRecognizer): SpeechRecognitionCallback = object : SpeechRecognitionCallback {
        override fun onReadyForSpeech() {
            if (recognizer !== instance) return
            callback?.onReadyForSpeech()
        }

        override fun onPartialResults(text: String) {
            if (recognizer !== instance) return
            callback?.onPartialResults(text)
        }

        override fun onResults(text: String) {
            if (recognizer !== instance) return
            fallbackRetryAttempted = false
            activeLocaleTag = null
            callback?.onResults(text)
        }

        override fun onError(errorCode: Int) {
            if (recognizer !== instance) return
            handleRecognizerError(errorCode)
        }
    }

    override fun setCallback(callback: SpeechRecognitionCallback?) {
        this.callback = callback
    }

    override fun startListening(languageTag: String?) {
        val locale = languageTag?.takeIf { it.isNotBlank() } ?: defaultLocaleTagProvider()
        fallbackRetryAttempted = false
        activeLocaleTag = locale
        val preferOnDevice = locale !in onDeviceUnsupportedLocales || !provider.isStandardRecognitionAvailable()
        val active = ensureRecognizer(preferOnDevice = preferOnDevice)
        try {
            active.startListening(locale)
        } catch (error: RuntimeException) {
            fallbackRetryAttempted = false
            activeLocaleTag = null
            throw error
        }
    }

    override fun stopListening() {
        recognizer?.stopListening()
    }

    override fun cancel() {
        fallbackRetryAttempted = false
        activeLocaleTag = null
        recognizer?.cancel()
    }

    override fun destroy() {
        fallbackRetryAttempted = false
        activeLocaleTag = null
        destroyCurrentRecognizer()
    }

    private fun handleRecognizerError(errorCode: Int) {
        val retryLocale = activeLocaleTag
        if (
            isLanguageError(errorCode) &&
            usingOnDeviceRecognizer &&
            !fallbackRetryAttempted &&
            retryLocale != null
        ) {
            onDeviceUnsupportedLocales += retryLocale
            destroyCurrentRecognizer()
            if (provider.isStandardRecognitionAvailable()) {
                fallbackRetryAttempted = true
                val standard = try {
                    provider.createStandardRecognizer()
                } catch (_: RuntimeException) {
                    null
                }
                if (standard != null) {
                    recognizer = standard
                    usingOnDeviceRecognizer = false
                    standard.setListener(createInstanceCallback(standard))
                    try {
                        standard.startListening(retryLocale)
                        return
                    } catch (_: RuntimeException) {
                        destroyCurrentRecognizer()
                    }
                }
            }
        }
        fallbackRetryAttempted = false
        activeLocaleTag = null
        callback?.onError(errorCode)
    }

    private fun ensureRecognizer(preferOnDevice: Boolean): PlatformSpeechRecognizer {
        val existing = recognizer
        if (existing != null) {
            if (!preferOnDevice && usingOnDeviceRecognizer) {
                destroyCurrentRecognizer()
            } else {
                return existing
            }
        }
        if (preferOnDevice && provider.isOnDeviceRecognitionAvailable()) {
            val onDevice = try {
                provider.createOnDeviceRecognizer()
            } catch (_: RuntimeException) {
                null
            }
            if (onDevice != null) {
                recognizer = onDevice
                usingOnDeviceRecognizer = true
                onDevice.setListener(createInstanceCallback(onDevice))
                return onDevice
            }
        }
        val standard = provider.createStandardRecognizer()
        recognizer = standard
        usingOnDeviceRecognizer = false
        standard.setListener(createInstanceCallback(standard))
        return standard
    }

    private fun destroyCurrentRecognizer() {
        val current = recognizer
        recognizer = null
        usingOnDeviceRecognizer = false
        if (current != null) {
            try {
                current.setListener(null)
            } catch (_: RuntimeException) {
            }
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

    companion object {
        private fun isLanguageError(errorCode: Int): Boolean = when (errorCode) {
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            -> true

            else -> false
        }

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
    private val onListeningStateChanged: (Boolean) -> Unit = {},
    private val audioFocusCoordinator: AppAudioFocusCoordinator? = null,
    private val systemAudioPolicyGate: SystemAudioPolicyGate? = null,
) : DefaultLifecycleObserver {

    constructor(
        context: Context,
        voiceController: VoiceController? = null,
        onListeningStateChanged: (Boolean) -> Unit = {},
        audioFocusCoordinator: AppAudioFocusCoordinator? = null,
        systemAudioPolicyGate: SystemAudioPolicyGate? = null,
    ) : this(
        clientFactory = { AndroidSpeechRecognizerClient(context) },
        voiceMicCoordinator = voiceController?.let { VoiceControllerMicCoordinator(it) },
        onListeningStateChanged = onListeningStateChanged,
        audioFocusCoordinator = audioFocusCoordinator,
        systemAudioPolicyGate = systemAudioPolicyGate,
    )

    private val _state = MutableStateFlow<DictationState>(DictationState.Idle)
    val state: StateFlow<DictationState> = _state.asStateFlow()

    private var client: SpeechRecognizerClient? = null
    private var voiceMicTemporarilyMuted = false
    private var notifiedListening = false
    private var stopRequested = false
    private var sequenceCounter = 0L
    private val activeFocusOwner = AtomicReference<Any?>(null)

    private fun notifyListeningState(listening: Boolean) {
        if (notifiedListening == listening) return
        notifiedListening = listening
        onListeningStateChanged(listening)
    }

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
            abandonDictationFocus()
            restoreVoiceMicIfNeeded()
            notifyListeningState(false)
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
            abandonDictationFocus()
            restoreVoiceMicIfNeeded()
            notifyListeningState(false)
            _state.value = DictationState.Error(
                errorCode = errorCode,
                message = mapErrorMessage(errorCode),
                recoverable = errorCode != SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS,
                sequence = ++sequenceCounter,
            )
        }
    }

    /** Begins listening for speech, gating on OS call mode and dictation audio focus. */
    fun startListening(languageTag: String? = null) {
        if (_state.value is DictationState.Listening) return
        stopRequested = false

        if (systemAudioPolicyGate?.isAudioModeNormal() == false) {
            _state.value = DictationState.Error(
                errorCode = SpeechRecognizer.ERROR_RECOGNIZER_BUSY,
                message = UiText.DynamicString(CALL_ACTIVE_ERROR_MESSAGE),
                recoverable = true,
                sequence = ++sequenceCounter,
            )
            return
        }

        val focusCoordinator = audioFocusCoordinator
        var focusOwner: Any? = null
        if (focusCoordinator != null) {
            abandonDictationFocus()
            val owner = Any()
            activeFocusOwner.set(owner)
            val result = focusCoordinator.requestDictationFocus(owner) { change ->
                onDictationFocusChange(owner, change)
            }
            if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED || activeFocusOwner.get() !== owner) {
                val _ = activeFocusOwner.compareAndSet(owner, null)
                _state.value = DictationState.Error(
                    errorCode = SpeechRecognizer.ERROR_AUDIO,
                    message = UiText.DynamicString(FOCUS_DENIED_ERROR_MESSAGE),
                    recoverable = true,
                    sequence = ++sequenceCounter,
                )
                return
            }
            focusOwner = owner
        }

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
        notifyListeningState(true)

        try {
            val activeClient = ensureClient()
            activeClient.startListening(languageTag)
        } catch (_: RuntimeException) {
            if (focusOwner != null) {
                abandonDictationFocus(expectedOwner = focusOwner)
            }
            restoreVoiceMicIfNeeded()
            notifyListeningState(false)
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
        cancelInternal(externalLoss = false, transientExternalLoss = false)
    }

    private fun cancelInternal(
        externalLoss: Boolean,
        transientExternalLoss: Boolean,
        expectedFocusOwner: Any? = null,
    ) {
        val wasListening = _state.value is DictationState.Listening
        stopRequested = false
        abandonDictationFocus(
            expectedOwner = expectedFocusOwner,
            externalLoss = externalLoss,
            transientExternalLoss = transientExternalLoss,
        )
        _state.value = DictationState.Idle
        restoreVoiceMicIfNeeded()
        notifyListeningState(false)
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
        abandonDictationFocus()
        _state.value = DictationState.Idle
        restoreVoiceMicIfNeeded()
        notifyListeningState(false)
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

    private fun onDictationFocusChange(
        owner: Any,
        focusChange: Int,
    ) {
        if (activeFocusOwner.get() !== owner) return
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                cancelInternal(
                    externalLoss = true,
                    transientExternalLoss = false,
                    expectedFocusOwner = owner,
                )
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                cancelInternal(
                    externalLoss = false,
                    transientExternalLoss = true,
                    expectedFocusOwner = owner,
                )
            }
        }
    }

    private fun abandonDictationFocus(
        expectedOwner: Any? = null,
        externalLoss: Boolean = false,
        transientExternalLoss: Boolean = false,
    ) {
        val owner = if (expectedOwner != null) {
            if (activeFocusOwner.compareAndSet(expectedOwner, null)) expectedOwner else null
        } else {
            activeFocusOwner.getAndSet(null)
        }
        if (owner != null) {
            audioFocusCoordinator?.abandonDictationFocus(
                owner = owner,
                externalLoss = externalLoss,
                transientExternalLoss = transientExternalLoss,
            )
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
        internal const val CALL_ACTIVE_ERROR_MESSAGE: String =
            "Voice dictation is unavailable during an active call."
        internal const val FOCUS_DENIED_ERROR_MESSAGE: String =
            "Voice dictation could not acquire audio focus. Try again."

        internal fun mapErrorMessage(errorCode: Int): UiText = when (errorCode) {
            SpeechRecognizer.ERROR_AUDIO ->
                UiText.StringResource(R.string.world_world_chat_bar_dictate_error_audio)

            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                UiText.StringResource(R.string.world_world_chat_bar_dictate_permission_denied)

            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                UiText.StringResource(R.string.world_world_chat_bar_dictate_error_network)

            SpeechRecognizer.ERROR_NO_MATCH ->
                UiText.StringResource(R.string.world_world_chat_bar_dictate_error_no_match)

            SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                UiText.StringResource(R.string.world_world_chat_bar_dictate_error_busy)

            SpeechRecognizer.ERROR_SERVER ->
                UiText.StringResource(R.string.world_world_chat_bar_dictate_error_server)

            SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                UiText.StringResource(R.string.world_world_chat_bar_dictate_error_speech_timeout)

            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            ->
                UiText.StringResource(R.string.world_world_chat_bar_dictate_error_language_unavailable)

            else ->
                UiText.StringResource(R.string.world_world_chat_bar_dictate_error_failed)
        }
    }
}
