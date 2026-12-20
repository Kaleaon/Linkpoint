package app.linkpoint.viewer.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import androidx.annotation.RequiresPermission
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.linkpoint.core.audio.MicPcmCaptureBuffer
import app.linkpoint.core.audio.WavPcmParser
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.audio.SystemAudioPolicyGate
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.ConfirmDiscardChangesDialog
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedDialog
import app.linkpoint.viewer.ui.components.ThemedLinearTrack
import app.linkpoint.viewer.ui.crystal.CrystalLoader
import app.linkpoint.viewer.ui.crystal.CrystalLoaderVariant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal interface MicCaptureAudioHandle {
    fun startRecording()
    fun read(
        buffer: ShortArray,
        offsetInShorts: Int,
        sizeInShorts: Int,
    ): Int
    fun stop()
    fun release()
}

internal interface MicPlaybackAudioHandle {
    val isInitialized: Boolean
        get() = true
    fun play()
    fun write(
        audioData: ShortArray,
        offsetInShorts: Int,
        sizeInShorts: Int,
    ): Int
    fun stop()
    fun release()
}

internal interface MicRecorderAudioFactory {
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    fun createRecorder(sampleRateHz: Int): MicCaptureAudioHandle

    fun createPlayer(sampleRateHz: Int): MicPlaybackAudioHandle
}

private object DefaultMicRecorderAudioFactory : MicRecorderAudioFactory {
    @RequiresPermission(Manifest.permission.RECORD_AUDIO)
    override fun createRecorder(sampleRateHz: Int): MicCaptureAudioHandle {
        val minBufBytes = AudioRecord.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBufBytes <= 0) {
            throw IllegalStateException("AudioRecord.getMinBufferSize returned $minBufBytes")
        }
        val bufferBytes = maxOf(minBufBytes * 2, sampleRateHz / 5 * 2)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRateHz,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufferBytes,
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IllegalStateException("AudioRecord failed to initialize (state=${recorder.state})")
        }
        return object : MicCaptureAudioHandle {
            override fun startRecording() = recorder.startRecording()

            override fun read(
                buffer: ShortArray,
                offsetInShorts: Int,
                sizeInShorts: Int,
            ): Int = recorder.read(buffer, offsetInShorts, sizeInShorts)

            override fun stop() = recorder.stop()

            override fun release() = recorder.release()
        }
    }

    override fun createPlayer(sampleRateHz: Int): MicPlaybackAudioHandle {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRateHz,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            throw IllegalStateException("AudioTrack.getMinBufferSize returned $minBuf")
        }
        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRateHz)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(minBuf.coerceAtLeast(4096))
            .build()
        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            throw IllegalStateException("AudioTrack failed to initialize (state=${track.state})")
        }
        return object : MicPlaybackAudioHandle {
            override val isInitialized: Boolean
                get() = track.state == AudioTrack.STATE_INITIALIZED

            override fun play() = track.play()

            override fun write(
                audioData: ShortArray,
                offsetInShorts: Int,
                sizeInShorts: Int,
            ): Int = track.write(audioData, offsetInShorts, sizeInShorts)

            override fun stop() = track.stop()

            override fun release() = track.release()
        }
    }
}

private class MicRecorderLocalizedException(
    val localizedReason: String,
) : IllegalStateException(localizedReason)

private fun mapRecorderErrorMessage(
    ctx: Context,
    err: Throwable,
): String = when (err) {
    is SecurityException -> ctx.getString(R.string.upload_mic_permission_denied)
    is MicRecorderLocalizedException -> err.localizedReason
    else -> ctx.getString(R.string.upload_mic_unavailable)
}

internal suspend fun captureMicPcmLoop(
    captureBuffer: MicPcmCaptureBuffer,
    isRecordingActive: () -> Boolean,
    readChunk: (ShortArray) -> Int,
    readErrorMessage: (Int) -> String,
    emptyCaptureMessage: String,
    onProgress: suspend (level: Float, elapsedSec: Float, remainingSec: Float) -> Unit,
): Result<ShortArray> {
    val chunk = ShortArray(2048)
    while (currentCoroutineContext().isActive && isRecordingActive() && !captureBuffer.isFull) {
        val read = readChunk(chunk)
        if (read > 0) {
            val _ = captureBuffer.append(chunk, read)
            val level = MicPcmCaptureBuffer.computeNormalizedLevel(chunk, read)
            val dur = captureBuffer.durationSec
            val rem = captureBuffer.remainingSec
            onProgress(level, dur, rem)
        } else if (read < 0) {
            return Result.failure(IllegalStateException(readErrorMessage(read)))
        }
    }
    val pcm = captureBuffer.toPcm16Array()
    if (pcm.isEmpty()) {
        return Result.failure(IllegalStateException(emptyCaptureMessage))
    }
    return Result.success(pcm)
}

internal suspend fun playMicPcmLoop(
    pcm: ShortArray,
    trackState: Int,
    isPlaybackActive: () -> Boolean,
    startPlay: () -> Unit,
    writeChunk: (ShortArray, Int, Int) -> Int,
    playbackFailedMessage: String,
    onProgress: suspend (Float) -> Unit,
): Result<Unit> {
    if (trackState != AudioTrack.STATE_INITIALIZED) {
        return Result.failure(IllegalStateException(playbackFailedMessage))
    }
    return runCatching {
        startPlay()
        var offset = 0
        val step = 2048
        val totalSamples = pcm.size.coerceAtLeast(1)
        while (currentCoroutineContext().isActive && isPlaybackActive() && offset < pcm.size) {
            val count = minOf(step, pcm.size - offset)
            val written = writeChunk(pcm, offset, count)
            if (written < 0) {
                error(playbackFailedMessage)
            }
            if (written == 0) break
            offset += written
            val progress = (offset.toFloat() / totalSamples.toFloat()).coerceIn(0f, 1f)
            onProgress(progress)
        }
    }.onFailure { err ->
        if (err is CancellationException) throw err
    }
}

/**
 * On-device microphone sound recorder dialog capturing 44.1 kHz mono 16-bit PCM up to 30 seconds
 * with live input level meter, countdown timer, and AudioTrack playback preview.
 *
 * Caller MUST verify/request `Manifest.permission.RECORD_AUDIO` on demand before showing this dialog.
 */
@Composable
internal fun MicSoundRecorderDialog(
    onRecorded: (wavBytes: ByteArray, suggestedName: String) -> Unit,
    onDismiss: () -> Unit,
    host: ViewerHost? = null,
    initialRecordedPcm: ShortArray? = null,
    captureRunner: (suspend (MicPcmCaptureBuffer, () -> Boolean, suspend (Float, Float, Float) -> Unit) -> Result<ShortArray>)? = null,
    playbackRunner: (suspend (ShortArray, () -> Boolean, suspend (Float) -> Unit) -> Result<Unit>)? = null,
    wavEncoder: (ShortArray) -> ByteArray = MicPcmCaptureBuffer::encodePcm16MonoToWav,
    audioFocusCoordinator: AppAudioFocusCoordinator? = host?.audioFocusCoordinator,
    systemAudioPolicyGate: SystemAudioPolicyGate? = host?.systemAudioPolicyGate,
    isVoiceOrRingingActive: () -> Boolean = { host?.isVoiceOrRingingActive() == true },
    audioFactory: MicRecorderAudioFactory = DefaultMicRecorderAudioFactory,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val captureBuffer = remember { MicPcmCaptureBuffer() }
    val recordingFlag = remember { AtomicBoolean(false) }
    val playingFlag = remember { AtomicBoolean(false) }
    val activeRecorder = remember { AtomicReference<MicCaptureAudioHandle?>(null) }
    val activePlayer = remember { AtomicReference<MicPlaybackAudioHandle?>(null) }
    val activeRecordFocusOwner = remember { AtomicReference<Any?>(null) }
    val activePlaybackFocusOwner = remember { AtomicReference<Any?>(null) }
    val recordJobRef = remember { AtomicReference<Job?>(null) }
    val playJobRef = remember { AtomicReference<Job?>(null) }

    var isRecording by remember { mutableStateOf(false) }
    var isPlaying by remember { mutableStateOf(false) }
    var isEncodingWav by remember { mutableStateOf(false) }
    var showDiscardConfirm by remember { mutableStateOf(false) }
    var recordedPcm by remember { mutableStateOf(initialRecordedPcm) }
    var elapsedSec by remember {
        mutableFloatStateOf(
            initialRecordedPcm?.let { it.size.toFloat() / WavPcmParser.SL_SAMPLE_RATE_HZ.toFloat() } ?: 0f,
        )
    }
    var remainingSec by remember {
        mutableFloatStateOf(
            (WavPcmParser.SL_MAX_SOUND_DURATION_SEC - elapsedSec).coerceAtLeast(0f),
        )
    }
    var liveLevel by remember { mutableFloatStateOf(0f) }
    var playbackProgress by remember { mutableFloatStateOf(0f) }
    var recorderError by remember { mutableStateOf<String?>(null) }

    fun abandonRecordFocus(
        owner: Any? = null,
        externalLoss: Boolean = false,
        transientExternalLoss: Boolean = false,
    ) {
        val releasedOwner = if (owner != null) {
            if (activeRecordFocusOwner.compareAndSet(owner, null)) owner else null
        } else {
            activeRecordFocusOwner.getAndSet(null)
        }
        if (releasedOwner != null) {
            audioFocusCoordinator?.abandonMicCaptureFocus(
                owner = releasedOwner,
                externalLoss = externalLoss,
                transientExternalLoss = transientExternalLoss,
            )
        }
    }

    fun abandonPlaybackFocus(
        owner: Any? = null,
        externalLoss: Boolean = false,
        transientExternalLoss: Boolean = false,
    ) {
        val releasedOwner = if (owner != null) {
            if (activePlaybackFocusOwner.compareAndSet(owner, null)) owner else null
        } else {
            activePlaybackFocusOwner.getAndSet(null)
        }
        if (releasedOwner != null) {
            audioFocusCoordinator?.abandonTonePreviewFocus(
                owner = releasedOwner,
                externalLoss = externalLoss,
                transientExternalLoss = transientExternalLoss,
            )
        }
    }

    fun stopPlayback(
        owner: Any? = null,
        externalLoss: Boolean = false,
        transientExternalLoss: Boolean = false,
        updateUiState: Boolean = true,
    ) {
        playingFlag.set(false)
        activePlayer.get()?.let { player ->
            val _ = runCatching { player.stop() }
        }
        playJobRef.getAndSet(null)?.cancel()
        if (updateUiState) {
            isPlaying = false
            playbackProgress = 0f
        }
        abandonPlaybackFocus(
            owner = owner,
            externalLoss = externalLoss,
            transientExternalLoss = transientExternalLoss,
        )
    }

    fun stopRecording(
        owner: Any? = null,
        externalLoss: Boolean = false,
        transientExternalLoss: Boolean = false,
    ) {
        recordingFlag.set(false)
        activeRecorder.get()?.let { recorder ->
            val _ = runCatching { recorder.stop() }
        }
        abandonRecordFocus(
            owner = owner,
            externalLoss = externalLoss,
            transientExternalLoss = transientExternalLoss,
        )
    }

    fun requestDismiss() {
        if (isEncodingWav) return
        if (recordedPcm != null && !isRecording) {
            stopPlayback()
            showDiscardConfirm = true
        } else {
            stopRecording()
            stopPlayback()
            onDismiss()
        }
    }

    DisposableEffect(lifecycleOwner, audioFocusCoordinator) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE || event == Lifecycle.Event.ON_STOP) {
                stopPlayback()
                stopRecording()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            stopPlayback()
            stopRecording()
            recordJobRef.getAndSet(null)?.cancel()
        }
    }

    fun startRecording() {
        if (isEncodingWav) return
        stopPlayback()
        abandonRecordFocus()
        if (captureRunner == null &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            recorderError = ctx.getString(R.string.upload_mic_permission_denied)
            return
        }
        if (isVoiceOrRingingActive() || systemAudioPolicyGate?.isAudioModeNormal() == false) {
            recorderError = ctx.getString(R.string.inventory_preview_status_voice_or_call_active)
            return
        }
        val focusOwner = Any()
        val focusExternalLoss = AtomicBoolean(false)
        val focusTransientLoss = AtomicBoolean(false)
        if (audioFocusCoordinator != null) {
            activeRecordFocusOwner.set(focusOwner)
            val focusResult = audioFocusCoordinator.requestMicCaptureFocus(focusOwner) { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> {
                        focusExternalLoss.set(true)
                        stopRecording(
                            owner = focusOwner,
                            externalLoss = true,
                            transientExternalLoss = false,
                        )
                    }

                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        focusTransientLoss.set(true)
                        stopRecording(
                            owner = focusOwner,
                            externalLoss = false,
                            transientExternalLoss = true,
                        )
                    }
                }
            }
            if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activeRecordFocusOwner.compareAndSet(focusOwner, null)
                recorderError = ctx.getString(R.string.inventory_preview_status_audio_focus_denied)
                return
            }
        }

        recorderError = null
        recordedPcm = null
        captureBuffer.reset()
        elapsedSec = 0f
        remainingSec = WavPcmParser.SL_MAX_SOUND_DURATION_SEC
        liveLevel = 0f
        recordingFlag.set(true)
        isRecording = true

        recordJobRef.set(
            scope.launch {
                val result = try {
                    withContext(ioDispatcher) {
                        if (captureRunner != null) {
                            try {
                                val mainExecutor = ContextCompat.getMainExecutor(ctx)
                                captureRunner(captureBuffer, { recordingFlag.get() }) { level, dur, rem ->
                                    // Never block the capture loop on the main
                                    // thread: a stalled UI (or a test thread
                                    // parked on a latch) would otherwise wedge
                                    // recording past a focus-loss stop.
                                    mainExecutor.execute {
                                        if (recordingFlag.get()) {
                                            liveLevel = level
                                            elapsedSec = dur
                                            remainingSec = rem
                                        }
                                    }
                                }.recoverCatching { err ->
                                    throw MicRecorderLocalizedException(
                                        err.message ?: ctx.getString(R.string.upload_mic_unavailable),
                                    )
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (err: Exception) {
                                Result.failure(err)
                            }
                        } else {
                            var recorder: MicCaptureAudioHandle? = null
                            var started = false
                            try {
                                if (!recordingFlag.get()) {
                                    return@withContext Result.success(captureBuffer.toPcm16Array())
                                }
                                if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                                    throw SecurityException("RECORD_AUDIO permission denied")
                                }
                                val created = audioFactory.createRecorder(WavPcmParser.SL_SAMPLE_RATE_HZ)
                                recorder = created
                                activeRecorder.set(created)
                                created.startRecording()
                                started = true
                                captureMicPcmLoop(
                                    captureBuffer = captureBuffer,
                                    isRecordingActive = { recordingFlag.get() },
                                    readChunk = { chunk -> created.read(chunk, 0, chunk.size) },
                                    readErrorMessage = { code -> ctx.getString(R.string.upload_mic_read_failed, code) },
                                    emptyCaptureMessage = ctx.getString(R.string.upload_mic_empty_capture),
                                    onProgress = { level, dur, rem ->
                                        // Post progress without suspending the
                                        // capture loop on Dispatchers.Main, as
                                        // playback already does via mainExecutor.
                                        ContextCompat.getMainExecutor(ctx).execute {
                                            if (recordingFlag.get()) {
                                                liveLevel = level
                                                elapsedSec = dur
                                                remainingSec = rem
                                            }
                                        }
                                    },
                                ).recoverCatching { err ->
                                    throw MicRecorderLocalizedException(
                                        err.message ?: ctx.getString(R.string.upload_mic_unavailable),
                                    )
                                }
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (err: Exception) {
                                if (!recordingFlag.get()) {
                                    Result.success(captureBuffer.toPcm16Array())
                                } else {
                                    Result.failure(err)
                                }
                            } finally {
                                if (recorder != null) {
                                    val _ = activeRecorder.compareAndSet(recorder, null)
                                    if (started) {
                                        val _ = runCatching { recorder.stop() }
                                    }
                                    val _ = runCatching { recorder.release() }
                                }
                            }
                        }
                    }
                } finally {
                    recordingFlag.set(false)
                    isRecording = false
                    liveLevel = 0f
                    abandonRecordFocus(
                        owner = focusOwner,
                        externalLoss = focusExternalLoss.get(),
                        transientExternalLoss = focusTransientLoss.get(),
                    )
                }
                result.onSuccess { pcm ->
                    if (pcm.isNotEmpty()) {
                        recordedPcm = pcm
                        elapsedSec = pcm.size.toFloat() / WavPcmParser.SL_SAMPLE_RATE_HZ.toFloat()
                        remainingSec = (WavPcmParser.SL_MAX_SOUND_DURATION_SEC - elapsedSec).coerceAtLeast(0f)
                    } else {
                        recorderError = ctx.getString(R.string.upload_mic_empty_capture)
                    }
                }.onFailure { err ->
                    recorderError = mapRecorderErrorMessage(ctx, err)
                }
            },
        )
    }

    fun startPlayback(pcm: ShortArray) {
        if (isEncodingWav) return
        stopPlayback()
        if (isVoiceOrRingingActive()) {
            recorderError = ctx.getString(R.string.inventory_preview_status_voice_or_call_active)
            return
        }
        if (systemAudioPolicyGate != null && !systemAudioPolicyGate.allowsTonePreview()) {
            recorderError = if (!systemAudioPolicyGate.isAudioModeNormal()) {
                ctx.getString(R.string.inventory_preview_status_voice_or_call_active)
            } else {
                ctx.getString(R.string.inventory_preview_status_system_policy_blocked)
            }
            return
        }
        recorderError = null
        val focusOwner = Any()
        val focusExternalLoss = AtomicBoolean(false)
        val focusTransientLoss = AtomicBoolean(false)
        if (audioFocusCoordinator != null) {
            activePlaybackFocusOwner.set(focusOwner)
            val focusResult = audioFocusCoordinator.requestTonePreviewFocus(focusOwner) { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS -> {
                        focusExternalLoss.set(true)
                        stopPlayback(
                            owner = focusOwner,
                            externalLoss = true,
                            transientExternalLoss = false,
                            updateUiState = false,
                        )
                    }

                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        focusTransientLoss.set(true)
                        stopPlayback(
                            owner = focusOwner,
                            externalLoss = false,
                            transientExternalLoss = true,
                            updateUiState = false,
                        )
                    }
                }
            }
            if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                val _ = activePlaybackFocusOwner.compareAndSet(focusOwner, null)
                recorderError = ctx.getString(R.string.inventory_preview_status_audio_focus_denied)
                return
            }
        }
        playingFlag.set(true)
        isPlaying = true
        playbackProgress = 0f
        playJobRef.set(
            scope.launch {
                var playbackError: Throwable? = null
                try {
                    withContext(ioDispatcher) {
                        val failedMessage = ctx.getString(R.string.upload_mic_playback_failed)
                        if (playbackRunner != null) {
                            try {
                                playbackRunner(pcm, { playingFlag.get() }) { progress ->
                                    ContextCompat.getMainExecutor(ctx).execute {
                                        if (playingFlag.get()) {
                                            playbackProgress = progress
                                        }
                                    }
                                }.getOrThrow()
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (err: Exception) {
                                if (playingFlag.get()) {
                                    playbackError = MicRecorderLocalizedException(
                                        err.message ?: failedMessage,
                                    )
                                }
                            }
                        } else {
                            var track: MicPlaybackAudioHandle? = null
                            var started = false
                            try {
                                if (!playingFlag.get()) return@withContext
                                val created = audioFactory.createPlayer(WavPcmParser.SL_SAMPLE_RATE_HZ)
                                track = created
                                if (!created.isInitialized) {
                                    playbackError = IllegalStateException("AudioTrack failed to initialize")
                                    return@withContext
                                }
                                activePlayer.set(created)
                                var lastReportedProgress = -1f
                                val mainExecutor = ContextCompat.getMainExecutor(ctx)
                                playMicPcmLoop(
                                    pcm = pcm,
                                    trackState = AudioTrack.STATE_INITIALIZED,
                                    isPlaybackActive = { playingFlag.get() },
                                    startPlay = {
                                        created.play()
                                        started = true
                                    },
                                    writeChunk = { buffer, offset, count -> created.write(buffer, offset, count) },
                                    playbackFailedMessage = failedMessage,
                                    onProgress = { progress ->
                                        if (progress >= 1f || progress - lastReportedProgress >= 0.05f) {
                                            lastReportedProgress = progress
                                            mainExecutor.execute {
                                                if (playingFlag.get()) {
                                                    playbackProgress = progress
                                                }
                                            }
                                        }
                                    },
                                ).getOrThrow()
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (err: Exception) {
                                if (playingFlag.get()) {
                                    playbackError = err
                                }
                            } finally {
                                if (track != null) {
                                    val _ = activePlayer.compareAndSet(track, null)
                                    if (started) {
                                        val _ = runCatching { track.stop() }
                                    }
                                    val _ = runCatching { track.release() }
                                }
                            }
                        }
                    }
                } finally {
                    playingFlag.set(false)
                    isPlaying = false
                    playbackProgress = 0f
                    abandonPlaybackFocus(
                        owner = focusOwner,
                        externalLoss = focusExternalLoss.get(),
                        transientExternalLoss = focusTransientLoss.get(),
                    )
                }
                playbackError?.let { err ->
                    recorderError = mapRecorderErrorMessage(ctx, err)
                }
            },
        )
    }

    ThemedDialog(
        title = stringResource(R.string.upload_mic_dialog_title),
        onDismissRequest = { requestDismiss() },
        dismissButton = {
            ThemedButton(
                enabled = !isEncodingWav,
                onClick = { requestDismiss() },
                variant = ThemedButtonVariant.OUTLINED,
                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("mic_record_cancel_btn"),
            ) {
                Text(stringResource(R.string.world_build_studio_close))
            }
        },
        confirmButton = {
            val pcm = recordedPcm
            if (pcm != null && pcm.isNotEmpty() && !isRecording) {
                ThemedButton(
                    enabled = !isEncodingWav,
                    onClick = {
                        if (isEncodingWav) return@ThemedButton
                        stopPlayback()
                        recorderError = null
                        isEncodingWav = true
                        scope.launch {
                            val encoded = withContext(Dispatchers.Default) {
                                runCatching {
                                    wavEncoder(pcm)
                                }
                            }
                            isEncodingWav = false
                            encoded.onSuccess { wavBytes ->
                                val stamp = System.currentTimeMillis() / 1000L
                                onRecorded(wavBytes, "mic_recording_$stamp.wav")
                            }.onFailure { err ->
                                recorderError = err.message ?: ctx.getString(R.string.upload_mic_encode_failed)
                            }
                        }
                    },
                    modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("mic_record_use_btn"),
                ) {
                    if (isEncodingWav) {
                        CrystalLoader(
                            size = 18.dp,
                            variant = CrystalLoaderVariant.Inline,
                            modifier = Modifier.testTag("mic_record_use_busy"),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.upload_mic_encoding))
                    } else {
                        Icon(Icons.Filled.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.upload_mic_use_clip))
                    }
                }
            }
        },
    ) {
        MicSoundRecorderDialogContent(
            isRecording = isRecording,
            isPlaying = isPlaying,
            isEncodingWav = isEncodingWav,
            recordedPcm = recordedPcm,
            elapsedSec = elapsedSec,
            remainingSec = remainingSec,
            liveLevel = liveLevel,
            playbackProgress = playbackProgress,
            recorderError = recorderError,
            onStartRecording = { startRecording() },
            onStopRecording = { stopRecording() },
            onStartPlayback = { pcm -> startPlayback(pcm) },
            onStopPlayback = { stopPlayback() },
        )
    }

    if (showDiscardConfirm) {
        ConfirmDiscardChangesDialog(
            title = stringResource(R.string.upload_mic_discard_title),
            message = stringResource(R.string.upload_mic_discard_body),
            discardLabel = stringResource(R.string.upload_mic_discard_confirm),
            keepEditingLabel = stringResource(R.string.upload_mic_discard_keep),
            discardTestTag = "mic_record_discard_confirm_btn",
            keepEditingTestTag = "mic_record_discard_keep_btn",
            onDiscard = {
                showDiscardConfirm = false
                stopRecording()
                stopPlayback()
                onDismiss()
            },
            onKeepEditing = {
                showDiscardConfirm = false
            },
        )
    }
}

@Composable
private fun MicSoundRecorderDialogContent(
    isRecording: Boolean,
    isPlaying: Boolean,
    isEncodingWav: Boolean,
    recordedPcm: ShortArray?,
    elapsedSec: Float,
    remainingSec: Float,
    liveLevel: Float,
    playbackProgress: Float,
    recorderError: String?,
    onStartRecording: () -> Unit,
    onStopRecording: () -> Unit,
    onStartPlayback: (ShortArray) -> Unit,
    onStopPlayback: () -> Unit,
) {
    val cs = MaterialTheme.colorScheme
    val density = LocalLinkpointLook.current.densityTokens
    Column(
        modifier = Modifier.fillMaxWidth().testTag("mic_record_dialog"),
        verticalArrangement = Arrangement.spacedBy(density.sectionSpacing),
    ) {
        Text(
            text = stringResource(R.string.upload_mic_hint),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.upload_mic_elapsed, elapsedSec),
                style = MaterialTheme.typography.titleMedium,
                color = if (isRecording) cs.error else cs.onSurface,
                modifier = Modifier.testTag("mic_record_elapsed"),
            )
            Text(
                text = stringResource(R.string.upload_mic_countdown, remainingSec),
                style = MaterialTheme.typography.labelLarge,
                color = cs.onSurfaceVariant,
                modifier = Modifier.testTag("mic_record_countdown"),
            )
        }

        Column(verticalArrangement = Arrangement.spacedBy(density.listSpacing / 2)) {
            Text(
                text = stringResource(R.string.upload_mic_level_label),
                style = MaterialTheme.typography.labelSmall,
                color = cs.onSurfaceVariant,
            )
            ThemedLinearTrack(
                progress = liveLevel.coerceIn(0f, 1f),
                height = 10.dp,
                contentDescription = stringResource(R.string.upload_mic_level_label),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("mic_record_level_meter"),
            )
        }

        if (isPlaying) {
            Column(verticalArrangement = Arrangement.spacedBy(density.listSpacing / 2)) {
                Text(
                    text = stringResource(R.string.upload_mic_playback_progress),
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
                ThemedLinearTrack(
                    progress = playbackProgress.coerceIn(0f, 1f),
                    height = 8.dp,
                    contentDescription = stringResource(R.string.upload_mic_playback_progress),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("mic_record_playback_progress"),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(density.listSpacing),
        ) {
            if (isRecording) {
                ThemedButton(
                    onClick = onStopRecording,
                    playInteractionSound = false,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("mic_record_stop_btn"),
                ) {
                    Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.upload_mic_stop))
                }
            } else {
                ThemedButton(
                    enabled = !isEncodingWav,
                    onClick = onStartRecording,
                    playInteractionSound = false,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("mic_record_start_btn"),
                ) {
                    Icon(
                        if (recordedPcm == null) Icons.Filled.Mic else Icons.Filled.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(
                            if (recordedPcm == null) R.string.upload_mic_start else R.string.upload_mic_retake,
                        ),
                    )
                }
            }

            if (recordedPcm != null && recordedPcm.isNotEmpty() && !isRecording) {
                ThemedButton(
                    enabled = !isEncodingWav,
                    onClick = {
                        if (isPlaying) onStopPlayback() else onStartPlayback(recordedPcm)
                    },
                    variant = ThemedButtonVariant.OUTLINED,
                    playInteractionSound = false,
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("mic_record_play_btn"),
                ) {
                    Icon(
                        if (isPlaying) Icons.Filled.Stop else Icons.Filled.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(
                            if (isPlaying) R.string.upload_mic_stop_play else R.string.upload_mic_play,
                        ),
                    )
                }
            }
        }

        recorderError?.let { err ->
            Text(
                text = err,
                color = cs.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("mic_record_error"),
            )
        }
    }
}
