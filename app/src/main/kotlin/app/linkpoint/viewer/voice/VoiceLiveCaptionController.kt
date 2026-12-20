package app.linkpoint.viewer.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import app.linkpoint.core.voice.VoiceController
import app.linkpoint.core.voice.VoiceParticipant
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.LocalizedContextProvider
import app.linkpoint.viewer.locale.AppLocaleController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Typed error states surfaced by on-device voice live captions for localized UI rendering. */
enum class VoiceCaptionError {
    LANGUAGE_UNAVAILABLE,
    RECOGNIZER_BUSY,
    AUDIO_INTERRUPTED,
    UNAVAILABLE,
}

/** A single speaker-attributed live caption line (partial or finalized). */
data class VoiceCaptionSegment(
    val id: Long,
    val speakerId: UUID?,
    val speakerName: String,
    val text: String,
    val timestampMs: Long,
    val isFinal: Boolean,
)

/** UI-observable state for incoming WebRTC voice live captions and session transcripts. */
data class VoiceCaptionState(
    val supported: Boolean = false,
    val enabled: Boolean = false,
    val active: Boolean = false,
    val activeSpeakerName: String? = null,
    val segments: List<VoiceCaptionSegment> = emptyList(),
    val partialSegment: VoiceCaptionSegment? = null,
    val error: VoiceCaptionError? = null,
) {
    /**
     * Returns up to [maxLines] latest lines for the compact overlay, combining recent finalized
     * segments with any live partial caption at the bottom.
     */
    fun visibleLines(maxLines: Int = 2): List<VoiceCaptionSegment> {
        if (maxLines <= 0) return emptyList()
        val partial = partialSegment?.takeIf { it.text.isNotBlank() }
        if (partial == null) {
            return segments.takeLast(maxLines)
        }
        val finalSlots = (maxLines - 1).coerceAtLeast(0)
        return segments.takeLast(finalSlots) + partial
    }

    /** Whether there is any finalized or partial caption content available to copy or save. */
    val hasTranscript: Boolean
        get() = segments.isNotEmpty() || !partialSegment?.text.isNullOrBlank()

    /** Formats the session transcript as timestamped `Speaker: text` lines for copy/save. */
    fun formatTranscript(formatTimestamp: (Long) -> String = ::formatCaptionTimestamp): String {
        val all = buildList {
            addAll(segments)
            val partial = partialSegment
            if (partial != null && partial.text.isNotBlank()) {
                add(partial)
            }
        }
        return all.joinToString(separator = "\n") { seg ->
            val time = formatTimestamp(seg.timestampMs)
            "[$time] ${seg.speakerName}: ${seg.text}"
        }
    }

    companion object {
        private val CAPTION_TIME_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US)

        internal fun formatCaptionTimestamp(timestampMs: Long): String = CAPTION_TIME_FORMATTER.format(Instant.ofEpochMilli(timestampMs).atZone(ZoneId.systemDefault()))
    }
}

/** Platform capability checks for API 33+ on-device pipe-fed speech recognition. */
object VoiceLiveCaptionCapabilities {
    /**
     * Live voice captions require Android 13 (API 33) for `RecognizerIntent.EXTRA_AUDIO_SOURCE`
     * and an installed on-device `SpeechRecognizer`.
     */
    fun isSupported(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return try {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context.applicationContext)
        } catch (_: RuntimeException) {
            false
        }
    }
}

/** Callback events emitted by a [VoiceCaptionRecognizerClient]. */
interface VoiceCaptionRecognizerCallback {
    fun onPartialCaption(text: String)
    fun onFinalCaption(text: String)
    fun onRecognizerError(errorCode: Int, recoverable: Boolean)
}

/** Abstraction over the pipe-fed on-device [SpeechRecognizer] for JVM unit testing. */
interface VoiceCaptionRecognizerClient {
    fun start(ringBuffer: VoiceCaptionPcmRingBuffer, callback: VoiceCaptionRecognizerCallback)
    fun start(
        ringBuffer: VoiceCaptionPcmRingBuffer,
        callback: VoiceCaptionRecognizerCallback,
        languageTagOverride: String?,
    ) {
        start(ringBuffer, callback)
    }
    fun stop()
    fun release()
}

/**
 * Android 13+ (API 33+) on-device [SpeechRecognizer] client fed from [VoiceCaptionPcmRingBuffer]
 * via a `ParcelFileDescriptor.createPipe()` stream.
 */
class AndroidPipeVoiceCaptionRecognizer(
    context: Context,
    private val languageTagProvider: () -> String = { resolveLanguageTag(context) },
) : VoiceCaptionRecognizerClient {
    private val appContext = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val running = AtomicBoolean(false)
    private val stateLock = Any()

    private var activeRingBuffer: VoiceCaptionPcmRingBuffer? = null
    private var activeCallback: VoiceCaptionRecognizerCallback? = null
    private var activeLanguageTagOverride: String? = null
    private var speechRecognizer: SpeechRecognizer? = null
    private var readPipeFd: ParcelFileDescriptor? = null
    private var writePipeFd: ParcelFileDescriptor? = null
    private var pumpThread: Thread? = null
    private var sessionGeneration: Long = 0L

    override fun start(ringBuffer: VoiceCaptionPcmRingBuffer, callback: VoiceCaptionRecognizerCallback) {
        startInternal(ringBuffer, callback, languageTagOverride = null)
    }

    override fun start(
        ringBuffer: VoiceCaptionPcmRingBuffer,
        callback: VoiceCaptionRecognizerCallback,
        languageTagOverride: String?,
    ) {
        startInternal(ringBuffer, callback, languageTagOverride = languageTagOverride)
    }

    private fun startInternal(
        ringBuffer: VoiceCaptionPcmRingBuffer,
        callback: VoiceCaptionRecognizerCallback,
        languageTagOverride: String?,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val gen: Long
        synchronized(stateLock) {
            if (running.getAndSet(true)) return
            activeRingBuffer = ringBuffer
            activeCallback = callback
            activeLanguageTagOverride = languageTagOverride?.takeIf { it.isNotBlank() }
            gen = ++sessionGeneration
        }
        ringBuffer.reset()
        postOnMain { startSessionOnMain(gen) }
    }

    override fun stop() {
        val prevBuffer: VoiceCaptionPcmRingBuffer?
        val prevThread: Thread?
        synchronized(stateLock) {
            if (!running.getAndSet(false)) return
            sessionGeneration++
            prevBuffer = activeRingBuffer
            activeRingBuffer = null
            activeCallback = null
            activeLanguageTagOverride = null
            prevThread = pumpThread
            pumpThread = null
        }
        prevBuffer?.close()
        closePipes()
        prevThread?.interrupt()
        postOnMain { destroyRecognizerOnMain() }
    }

    override fun release() {
        stop()
    }

    private fun startSessionOnMain(expectedGeneration: Long) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val ringBuffer: VoiceCaptionPcmRingBuffer
        val callback: VoiceCaptionRecognizerCallback
        synchronized(stateLock) {
            if (!running.get() || sessionGeneration != expectedGeneration) return
            ringBuffer = activeRingBuffer ?: return
            callback = activeCallback ?: return
        }

        destroyRecognizerOnMain()
        closePipes()

        val pipe = try {
            ParcelFileDescriptor.createPipe()
        } catch (_: IOException) {
            callback.onRecognizerError(SpeechRecognizer.ERROR_AUDIO, recoverable = false)
            return
        }
        val readFd = pipe[0]
        val writeFd = pipe[1]

        val recognizer = try {
            if (!SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)) {
                closeQuietly(readFd)
                closeQuietly(writeFd)
                callback.onRecognizerError(SpeechRecognizer.ERROR_CLIENT, recoverable = false)
                return
            }
            SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
        } catch (_: RuntimeException) {
            closeQuietly(readFd)
            closeQuietly(writeFd)
            callback.onRecognizerError(SpeechRecognizer.ERROR_CLIENT, recoverable = false)
            return
        }

        synchronized(stateLock) {
            if (!running.get() || sessionGeneration != expectedGeneration) {
                closeQuietly(readFd)
                closeQuietly(writeFd)
                val _ = runCatching { recognizer.destroy() }
                return
            }
            speechRecognizer = recognizer
            readPipeFd = readFd
            writePipeFd = writeFd
        }

        recognizer.setRecognitionListener(
            object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) = Unit
                override fun onBeginningOfSpeech() = Unit
                override fun onRmsChanged(rmsdB: Float) = Unit
                override fun onBufferReceived(buffer: ByteArray?) = Unit
                override fun onEndOfSpeech() = Unit
                override fun onEvent(eventType: Int, params: Bundle?) = Unit

                override fun onPartialResults(partialResults: Bundle?) {
                    if (!isGenerationActive(expectedGeneration)) return
                    val text = extractBestTranscript(partialResults)
                    if (text.isNotEmpty()) {
                        callback.onPartialCaption(text)
                    }
                }

                override fun onSegmentResults(segmentResults: Bundle) {
                    if (!isGenerationActive(expectedGeneration)) return
                    val text = extractBestTranscript(segmentResults)
                    if (text.isNotEmpty()) {
                        callback.onFinalCaption(text)
                    }
                }

                override fun onResults(results: Bundle?) {
                    if (!isGenerationActive(expectedGeneration)) return
                    val text = extractBestTranscript(results)
                    if (text.isNotEmpty()) {
                        callback.onFinalCaption(text)
                    }
                    scheduleRestart(expectedGeneration)
                }

                override fun onEndOfSegmentedSession() {
                    if (!isGenerationActive(expectedGeneration)) return
                    scheduleRestart(expectedGeneration)
                }

                override fun onError(error: Int) {
                    if (!isGenerationActive(expectedGeneration)) return
                    val recoverable = error == SpeechRecognizer.ERROR_NO_MATCH ||
                        error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                    callback.onRecognizerError(error, recoverable = recoverable)
                    if (recoverable) {
                        scheduleRestart(expectedGeneration)
                    }
                }
            },
        )

        val resolvedLanguageTag = synchronized(stateLock) { activeLanguageTagOverride } ?: languageTagProvider()
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, appContext.packageName)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, resolvedLanguageTag)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, readFd)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, VoiceCaptionPcmRingBuffer.TARGET_SAMPLE_RATE_HZ)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, VoiceCaptionPcmRingBuffer.TARGET_CHANNEL_COUNT)
            putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE)
        }

        startPumpThread(expectedGeneration, ringBuffer, writeFd)
        try {
            recognizer.startListening(intent)
        } catch (_: RuntimeException) {
            closePipes()
            destroyRecognizerOnMain()
            callback.onRecognizerError(SpeechRecognizer.ERROR_CLIENT, recoverable = false)
        }
    }

    private fun startPumpThread(
        expectedGeneration: Long,
        ringBuffer: VoiceCaptionPcmRingBuffer,
        writeFd: ParcelFileDescriptor,
    ) {
        val thread = Thread(
            {
                val chunk = ByteArray(PUMP_CHUNK_BYTES)
                try {
                    ParcelFileDescriptor.AutoCloseOutputStream(writeFd).use { out ->
                        while (isGenerationActive(expectedGeneration) && !Thread.currentThread().isInterrupted) {
                            val read = ringBuffer.read(chunk, 0, chunk.size, timeoutMs = 150L)
                            if (read < 0) break
                            if (read > 0) {
                                out.write(chunk, 0, read)
                            }
                        }
                    }
                } catch (_: IOException) {
                    // Pipe closed on stop/restart.
                }
            },
            "LinkpointVoiceCaptionPipe",
        ).apply {
            isDaemon = true
        }
        synchronized(stateLock) {
            pumpThread?.interrupt()
            pumpThread = thread
        }
        thread.start()
    }

    private fun scheduleRestart(previousGeneration: Long) {
        val nextGen: Long
        synchronized(stateLock) {
            if (!running.get() || sessionGeneration != previousGeneration) return
            nextGen = ++sessionGeneration
        }
        mainHandler.postDelayed({ startSessionOnMain(nextGen) }, RESTART_DELAY_MS)
    }

    private fun isGenerationActive(expectedGeneration: Long): Boolean = synchronized(stateLock) {
        running.get() && sessionGeneration == expectedGeneration
    }

    private fun destroyRecognizerOnMain() {
        val current = synchronized(stateLock) {
            val r = speechRecognizer
            speechRecognizer = null
            r
        }
        if (current != null) {
            val _ = runCatching { current.setRecognitionListener(null) }
            val _ = runCatching { current.cancel() }
            val _ = runCatching { current.destroy() }
        }
    }

    private fun closePipes() {
        val r: ParcelFileDescriptor?
        val w: ParcelFileDescriptor?
        synchronized(stateLock) {
            r = readPipeFd
            w = writePipeFd
            readPipeFd = null
            writePipeFd = null
        }
        closeQuietly(w)
        closeQuietly(r)
    }

    private fun postOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            val _ = mainHandler.post(block)
        }
    }

    private fun extractBestTranscript(bundle: Bundle?): String {
        val matches = bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: return ""
        return matches.firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    }

    private fun closeQuietly(pfd: ParcelFileDescriptor?) {
        if (pfd != null) {
            val _ = runCatching { pfd.close() }
        }
    }

    companion object {
        private const val PUMP_CHUNK_BYTES = 1600 // 50 ms of 16 kHz mono PCM16
        private const val RESTART_DELAY_MS = 200L

        internal fun resolveLanguageTag(context: Context): String {
            val appContext = context.applicationContext ?: context
            val activeTag = AppLocaleController.readActiveTag(appContext)
            return activeTag.ifEmpty { AppLocaleController.resolveSystemLocale(appContext).toLanguageTag() }
        }

        internal fun resolveLanguageTagForRefresh(context: Context): String {
            val localized = LocalizedContextProvider.wrap(context)
            val configTag = runCatching {
                val locales = localized.resources?.configuration?.locales
                if (locales != null && !locales.isEmpty) locales[0]?.toLanguageTag().orEmpty() else ""
            }.getOrDefault("")
            if (configTag.isNotBlank() && configTag != "und") {
                return configTag
            }
            return resolveLanguageTag(context)
        }
    }
}

/**
 * Coordinates opt-in incoming WebRTC voice live captions:
 * - Gates audio tapping and recognizer lifecycle on API 33+ on-device availability, user opt-in,
 *   and active voice connection.
 * - Feeds decoded remote PCM frames into a bounded [VoiceCaptionPcmRingBuffer].
 * - Correlates partial and finalized caption segments with the active speaking remote participant
 *   from [VoiceController.participants] so each caption displays the speaker's name.
 */
class VoiceLiveCaptionController(
    private val isSupportedProvider: () -> Boolean,
    private val recognizerClient: VoiceCaptionRecognizerClient,
    private val setAudioTap: (enabled: Boolean, sink: VoiceRemoteAudioSink?) -> Unit,
    private val resolveSpeakerName: (UUID) -> String?,
    private val localAgentIdProvider: () -> UUID? = { null },
    private val unknownSpeakerLabel: String = "—",
    private val initialEnabled: Boolean = false,
    private val maxStoredSegments: Int = DEFAULT_MAX_SEGMENTS,
    private val speakerHoldWindowMs: Long = DEFAULT_SPEAKER_HOLD_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    internal val ringBuffer: VoiceCaptionPcmRingBuffer = VoiceCaptionPcmRingBuffer(),
) {
    constructor(
        context: Context,
        voiceEngine: AndroidWebRtcVoiceEngine,
        resolveSpeakerName: (UUID) -> String?,
        localAgentIdProvider: () -> UUID?,
        initialEnabled: Boolean = false,
    ) : this(
        isSupportedProvider = { VoiceLiveCaptionCapabilities.isSupported(context) },
        recognizerClient = AndroidPipeVoiceCaptionRecognizer(context),
        setAudioTap = { enabled, sink -> voiceEngine.setRemoteAudioTap(enabled, sink) },
        resolveSpeakerName = resolveSpeakerName,
        localAgentIdProvider = localAgentIdProvider,
        initialEnabled = initialEnabled,
    )

    private val lock = Any()
    private val supported: Boolean = isSupportedProvider()
    private var enabled: Boolean = supported && initialEnabled
    private var voiceSessionState: VoiceSessionState = VoiceSessionState.IDLE
    private var pipelineActive: Boolean = false
    private var nextSegmentId: Long = 1L
    private var lastActiveSpeakerId: UUID? = null
    private var lastActiveSpeakerName: String? = null
    private var lastSpeakerSeenAtMs: Long = 0L
    private var currentParticipants: Map<UUID, VoiceParticipant> = emptyMap()
    private var observerJobs: List<Job> = emptyList()

    private val _state = MutableStateFlow(
        VoiceCaptionState(
            supported = supported,
            enabled = enabled,
            active = false,
        ),
    )
    val state: StateFlow<VoiceCaptionState> = _state.asStateFlow()

    private val pcmSink = VoiceRemoteAudioSink { audioData, bitsPerSample, sampleRate, channels, frames, _ ->
        if (!pipelineActive) return@VoiceRemoteAudioSink
        val _ = ringBuffer.writePcm16(
            audioData = audioData,
            bitsPerSample = bitsPerSample,
            sampleRate = sampleRate,
            channelCount = channels,
            numberOfFrames = frames,
        )
    }

    private val recognizerCallback = object : VoiceCaptionRecognizerCallback {
        override fun onPartialCaption(text: String) {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return
            synchronized(lock) {
                if (!pipelineActive) return
                val (speakerId, speakerName) = resolveCurrentSpeakerLocked()
                val partial = VoiceCaptionSegment(
                    id = nextSegmentId,
                    speakerId = speakerId,
                    speakerName = speakerName,
                    text = trimmed,
                    timestampMs = clockMs(),
                    isFinal = false,
                )
                _state.value = _state.value.copy(
                    activeSpeakerName = speakerName.takeIf { it != unknownSpeakerLabel },
                    partialSegment = partial,
                    error = null,
                )
            }
        }

        override fun onFinalCaption(text: String) {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return
            synchronized(lock) {
                if (!pipelineActive) return
                val (speakerId, speakerName) = resolveCurrentSpeakerLocked()
                val finalized = VoiceCaptionSegment(
                    id = nextSegmentId++,
                    speakerId = speakerId,
                    speakerName = speakerName,
                    text = trimmed,
                    timestampMs = clockMs(),
                    isFinal = true,
                )
                val updated = (_state.value.segments + finalized).takeLast(maxStoredSegments)
                _state.value = _state.value.copy(
                    activeSpeakerName = speakerName.takeIf { it != unknownSpeakerLabel },
                    segments = updated,
                    partialSegment = null,
                    error = null,
                )
            }
        }

        override fun onRecognizerError(errorCode: Int, recoverable: Boolean) {
            synchronized(lock) {
                if (!pipelineActive) return
                if (recoverable) {
                    _state.value = _state.value.copy(partialSegment = null)
                } else {
                    _state.value = _state.value.copy(
                        partialSegment = null,
                        error = mapError(errorCode),
                    )
                }
            }
        }
    }

    /** Subscribes to [voiceController]'s session state and participant speaking updates. */
    fun startObserving(scope: CoroutineScope, voiceController: VoiceController) {
        synchronized(lock) {
            observerJobs.forEach { it.cancel() }
            observerJobs = listOf(
                scope.launch {
                    voiceController.state.collect { onVoiceSessionStateChanged(it) }
                },
                scope.launch {
                    voiceController.participants.collect { onParticipantsUpdated(it) }
                },
            )
        }
    }

    /** Enables or disables live captions. Ignored when unsupported on the current device/API. */
    fun setEnabled(enable: Boolean) {
        synchronized(lock) {
            if (!supported) {
                enabled = false
                _state.value = _state.value.copy(supported = false, enabled = false, active = false)
                return
            }
            if (enabled == enable) return
            enabled = enable
            _state.value = _state.value.copy(
                enabled = enable,
                error = if (!enable) null else _state.value.error,
            )
            reconcilePipelineLocked()
        }
    }

    /** Updates the observed WebRTC voice session state and reconciles capture/recognition. */
    fun onVoiceSessionStateChanged(newState: VoiceSessionState) {
        synchronized(lock) {
            val wasConnected = voiceSessionState == VoiceSessionState.CONNECTED
            voiceSessionState = newState
            if (!wasConnected && newState == VoiceSessionState.CONNECTED) {
                // New voice session starts fresh speaker tracking.
                lastActiveSpeakerId = null
                lastActiveSpeakerName = null
                lastSpeakerSeenAtMs = 0L
            }
            reconcilePipelineLocked()
        }
    }

    /** Updates the current WebRTC voice participant energy/speaking snapshot. */
    fun onParticipantsUpdated(participants: Map<UUID, VoiceParticipant>) {
        synchronized(lock) {
            currentParticipants = participants
            val localId = localAgentIdProvider()
            val topSpeaker = participants.values
                .asSequence()
                .filter { it.speaking && it.agentId != localId }
                .maxByOrNull { it.level }
            if (topSpeaker != null) {
                val resolved = resolveDisplayName(topSpeaker.agentId)
                lastActiveSpeakerId = topSpeaker.agentId
                lastActiveSpeakerName = resolved
                lastSpeakerSeenAtMs = clockMs()
                if (_state.value.activeSpeakerName != resolved) {
                    _state.value = _state.value.copy(activeSpeakerName = resolved)
                }
            }
        }
    }

    /**
     * Restarts an active on-device recognition session so the recognizer rebuilds its
     * `RecognizerIntent` with the latest active app locale while keeping finalized [VoiceCaptionState.segments].
     */
    fun refreshLocale(refreshContext: Context? = null) {
        val languageTagOverride = refreshContext?.let {
            AndroidPipeVoiceCaptionRecognizer.resolveLanguageTagForRefresh(it)
        }
        synchronized(lock) {
            if (!pipelineActive) return
            stopPipelineLocked()
            reconcilePipelineLocked(languageTagOverride = languageTagOverride)
        }
    }

    /** Clears stored session transcript lines and any live partial caption. */
    fun clearTranscript() {
        synchronized(lock) {
            _state.value = _state.value.copy(
                segments = emptyList(),
                partialSegment = null,
                error = null,
            )
        }
    }

    /** Stops captioning and clears session-scoped transcript data (e.g. on logout/account switch). */
    fun resetForDisconnect() {
        synchronized(lock) {
            voiceSessionState = VoiceSessionState.IDLE
            currentParticipants = emptyMap()
            lastActiveSpeakerId = null
            lastActiveSpeakerName = null
            lastSpeakerSeenAtMs = 0L
            stopPipelineLocked()
            _state.value = _state.value.copy(
                active = false,
                activeSpeakerName = null,
                segments = emptyList(),
                partialSegment = null,
                error = null,
            )
        }
    }

    /** Releases observers, audio tap, ring buffer, and recognizer resources. */
    fun release() {
        synchronized(lock) {
            observerJobs.forEach { it.cancel() }
            observerJobs = emptyList()
            stopPipelineLocked()
            recognizerClient.release()
        }
    }

    private fun reconcilePipelineLocked(languageTagOverride: String? = null) {
        val shouldRun = supported && enabled && voiceSessionState == VoiceSessionState.CONNECTED
        if (shouldRun && !pipelineActive) {
            pipelineActive = true
            ringBuffer.reset()
            setAudioTap(true, pcmSink)
            if (languageTagOverride != null) {
                recognizerClient.start(ringBuffer, recognizerCallback, languageTagOverride)
            } else {
                recognizerClient.start(ringBuffer, recognizerCallback)
            }
            _state.value = _state.value.copy(active = true, error = null)
        } else if (!shouldRun && pipelineActive) {
            stopPipelineLocked()
        }
    }

    private fun stopPipelineLocked() {
        pipelineActive = false
        setAudioTap(false, null)
        ringBuffer.close()
        recognizerClient.stop()
        _state.value = _state.value.copy(
            active = false,
            partialSegment = null,
        )
    }

    private fun resolveCurrentSpeakerLocked(): Pair<UUID?, String> {
        val localId = localAgentIdProvider()
        val now = clockMs()
        val activeSpeaking = currentParticipants.values
            .asSequence()
            .filter { it.speaking && it.agentId != localId }
            .maxByOrNull { it.level }
        if (activeSpeaking != null) {
            val name = resolveDisplayName(activeSpeaking.agentId)
            lastActiveSpeakerId = activeSpeaking.agentId
            lastActiveSpeakerName = name
            lastSpeakerSeenAtMs = now
            return activeSpeaking.agentId to name
        }
        val heldId = lastActiveSpeakerId
        val heldName = lastActiveSpeakerName
        if (heldId != null && heldName != null && (now - lastSpeakerSeenAtMs) <= speakerHoldWindowMs) {
            return heldId to heldName
        }
        return null to unknownSpeakerLabel
    }

    private fun resolveDisplayName(agentId: UUID): String {
        val resolved = resolveSpeakerName(agentId)?.trim()
        return if (!resolved.isNullOrEmpty() && resolved != "—") {
            resolved
        } else {
            agentId.toString().take(8)
        }
    }

    companion object {
        const val DEFAULT_MAX_SEGMENTS: Int = 200
        const val DEFAULT_SPEAKER_HOLD_MS: Long = 2_500L

        internal fun mapError(errorCode: Int): VoiceCaptionError = when (errorCode) {
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED,
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE,
            -> VoiceCaptionError.LANGUAGE_UNAVAILABLE

            SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                VoiceCaptionError.RECOGNIZER_BUSY

            SpeechRecognizer.ERROR_AUDIO ->
                VoiceCaptionError.AUDIO_INTERRUPTED

            else ->
                VoiceCaptionError.UNAVAILABLE
        }
    }
}
