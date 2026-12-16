package app.linkpoint.viewer.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import app.linkpoint.core.audio.BinauralHrtfMixer
import app.linkpoint.core.audio.SoundAssets
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.net.Messages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Host-owned controller for local-only inventory sound previews.
 *
 * Mirrors [NotificationTonePreviewController]: enforces [AudioSettings.effectiveSoundOn],
 * foreground state, active voice/ringing suppression, asset readiness, and
 * [SystemAudioPolicyGate.allowsTonePreview]; acquires transient ducking focus via
 * [AppAudioFocusCoordinator.requestTonePreviewFocus] with monotonic generation tokens; and plays
 * decoded Ogg Vorbis audio through a dedicated non-spatial stereo player bridge decoupled from
 * [AndroidSoundBackend]. Emits zero Second Life simulator packets.
 */
class InventorySoundPreviewController internal constructor(
    private val scope: CoroutineScope,
    private val assets: SoundAssets,
    private val settings: StateFlow<AudioSettings>,
    private val policyGate: SystemAudioPolicyGate,
    private val audioFocusCoordinator: AppAudioFocusCoordinator,
    private val isAppInForeground: () -> Boolean,
    private val isVoiceOrRingingActive: () -> Boolean,
    private val bridge: SoundPreviewPlayerBridge,
    private val stagedFileProvider: (UUID) -> File? = { null },
) {
    constructor(
        sounds: SoundFetcher,
        stagedDirProvider: () -> File,
        scope: CoroutineScope,
        settings: StateFlow<AudioSettings>,
        policyGate: SystemAudioPolicyGate,
        audioFocusCoordinator: AppAudioFocusCoordinator,
        isAppInForeground: () -> Boolean,
        isVoiceOrRingingActive: () -> Boolean,
    ) : this(
        scope = scope,
        assets = sounds,
        settings = settings,
        policyGate = policyGate,
        audioFocusCoordinator = audioFocusCoordinator,
        isAppInForeground = isAppInForeground,
        isVoiceOrRingingActive = isVoiceOrRingingActive,
        bridge = AndroidSoundPreviewPlayerBridge(
            scope = scope,
            sounds = sounds,
            stagedFileProvider = { id ->
                File(stagedDirProvider(), "$id.ogg").takeIf { it.isFile && it.length() > 0L }
            },
        ),
        stagedFileProvider = { id ->
            File(stagedDirProvider(), "$id.ogg").takeIf { it.isFile && it.length() > 0L }
        },
    )

    private val lock = Any()
    private var previewGeneration: Long = 0L
    private var activeFocusOwner: Any? = null
    private var activePlaybackToken: Long? = null
    private var focusAcquired: Boolean = false
    private val settingsJob: Job

    private val _playingSoundId = MutableStateFlow<UUID?>(null)

    /** Currently auditioned local inventory sound UUID, or `null` when idle. */
    val playingSoundId: StateFlow<UUID?> = _playingSoundId.asStateFlow()

    init {
        settingsJob = scope.launch {
            settings.collect { cfg ->
                onSettingsChanged(cfg)
            }
        }
    }

    /**
     * Stops any active preview, validates [AudioSettings.effectiveSoundOn], foreground state,
     * voice/ringing suppression, asset readiness, and [SystemAudioPolicyGate.allowsTonePreview],
     * acquires transient ducking focus via [AppAudioFocusCoordinator.requestTonePreviewFocus],
     * and plays [soundId] locally through the dedicated non-spatial stereo bridge.
     */
    fun play(soundId: UUID): Boolean {
        stop()

        if (soundId == Messages.NULL_UUID) return false
        val cfg = settings.value
        if (!cfg.effectiveSoundOn) return false
        if (!isAppInForeground()) return false
        if (isVoiceOrRingingActive()) return false
        if (!isAssetReady(soundId)) return false
        if (!policyGate.allowsTonePreview()) return false

        val attemptFocusOwner = Any()
        val gen = synchronized(lock) {
            val nextGen = ++previewGeneration
            activeFocusOwner = attemptFocusOwner
            activePlaybackToken = nextGen
            focusAcquired = false
            nextGen
        }

        val focusResult = audioFocusCoordinator.requestTonePreviewFocus(attemptFocusOwner) { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_LOSS -> stopIfGeneration(gen, externalLoss = true)
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> stopIfGeneration(gen, externalLoss = false, transientExternalLoss = true)
            }
        }
        if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            synchronized(lock) {
                if (previewGeneration == gen) {
                    activeFocusOwner = null
                    activePlaybackToken = null
                    focusAcquired = false
                    _playingSoundId.value = null
                }
            }
            return false
        }

        val stillCurrentBeforePlay = synchronized(lock) {
            if (previewGeneration == gen) {
                focusAcquired = true
                true
            } else {
                false
            }
        }
        if (!stillCurrentBeforePlay) {
            audioFocusCoordinator.abandonTonePreviewFocus(attemptFocusOwner)
            return false
        }

        val initialVolume = settings.value.effectiveSoundVolume.coerceIn(0f, 1f)
        val started = runCatching {
            bridge.play(gen, soundId, initialVolume) {
                stopIfGeneration(gen, externalLoss = false)
            }
        }.getOrDefault(false)
        if (!started) {
            val shouldAbandon = synchronized(lock) {
                if (previewGeneration == gen) {
                    val held = focusAcquired
                    focusAcquired = false
                    activeFocusOwner = null
                    activePlaybackToken = null
                    _playingSoundId.value = null
                    held
                } else {
                    false
                }
            }
            if (shouldAbandon) {
                audioFocusCoordinator.abandonTonePreviewFocus(attemptFocusOwner)
            }
            return false
        }

        var stopOrphan = false
        synchronized(lock) {
            if (previewGeneration != gen) {
                stopOrphan = true
            } else {
                _playingSoundId.value = soundId
            }
        }
        if (stopOrphan) {
            val _ = runCatching { bridge.stop(gen) }
            audioFocusCoordinator.abandonTonePreviewFocus(attemptFocusOwner)
            return false
        }
        return true
    }

    /** Stops any active preview playback and releases tone preview focus immediately. Idempotent. */
    fun stop() {
        val tokenToStop: Long?
        val ownerToAbandon: Any?
        synchronized(lock) {
            val active = _playingSoundId.value != null || focusAcquired || activePlaybackToken != null
            tokenToStop = if (active) activePlaybackToken else null
            ownerToAbandon = if (focusAcquired) activeFocusOwner else null
            activeFocusOwner = null
            activePlaybackToken = null
            focusAcquired = false
            previewGeneration++
            _playingSoundId.value = null
        }
        if (tokenToStop != null) {
            val _ = runCatching { bridge.stop(tokenToStop) }
        }
        if (ownerToAbandon != null) {
            audioFocusCoordinator.abandonTonePreviewFocus(ownerToAbandon, externalLoss = false)
        }
    }

    /** Applies live [AudioSettings] changes: stops immediately when muted, or updates playback volume. */
    internal fun onSettingsChanged(cfg: AudioSettings) {
        if (!cfg.effectiveSoundOn) {
            stop()
            return
        }
        val token = synchronized(lock) {
            if (_playingSoundId.value != null) activePlaybackToken else null
        } ?: return
        val vol = cfg.effectiveSoundVolume.coerceIn(0f, 1f)
        val _ = runCatching { bridge.setVolume(token, vol) }
    }

    /** Stops active playback, releases focus, and cancels internal observers on host shutdown. */
    fun release() {
        settingsJob.cancel()
        stop()
    }

    private fun isAssetReady(soundId: UUID): Boolean {
        if (assets.isReady(soundId)) return true
        val staged = stagedFileProvider(soundId)
        return staged != null && staged.isFile && staged.length() > 0L
    }

    private fun stopIfGeneration(
        gen: Long,
        externalLoss: Boolean = false,
        transientExternalLoss: Boolean = false,
    ) {
        val tokenToStop: Long?
        val ownerToAbandon: Any?
        synchronized(lock) {
            if (previewGeneration != gen) return
            val active = _playingSoundId.value != null || focusAcquired || activePlaybackToken != null
            tokenToStop = if (active) activePlaybackToken else null
            ownerToAbandon = if (focusAcquired) activeFocusOwner else null
            activeFocusOwner = null
            activePlaybackToken = null
            focusAcquired = false
            previewGeneration++
            _playingSoundId.value = null
        }
        if (tokenToStop != null) {
            val _ = runCatching { bridge.stop(tokenToStop) }
        }
        if (ownerToAbandon != null) {
            audioFocusCoordinator.abandonTonePreviewFocus(
                owner = ownerToAbandon,
                externalLoss = externalLoss,
                transientExternalLoss = transientExternalLoss,
            )
        }
    }

    internal interface SoundPreviewPlayerBridge {
        fun play(
            token: Long,
            soundId: UUID,
            volume: Float,
            onCompleted: () -> Unit,
        ): Boolean

        fun setVolume(
            token: Long,
            volume: Float,
        )

        fun stop(token: Long)
    }

    private class AndroidSoundPreviewPlayerBridge(
        private val scope: CoroutineScope,
        private val sounds: SoundFetcher,
        private val stagedFileProvider: (UUID) -> File?,
    ) : SoundPreviewPlayerBridge {
        private class PlaybackHandle(
            initialVolume: Float,
        ) {
            val stopped = AtomicBoolean(false)
            val volume = AtomicReference(initialVolume.coerceIn(0f, 1f))
            val track = AtomicReference<AudioTrack?>(null)
            var job: Job? = null
        }

        private val bridgeLock = Any()
        private val activeHandles = LinkedHashMap<Long, PlaybackHandle>()

        override fun play(
            token: Long,
            soundId: UUID,
            volume: Float,
            onCompleted: () -> Unit,
        ): Boolean {
            val bytes = sounds.peek(soundId)?.bytes
            val stagedFile = stagedFileProvider(soundId)
            if (bytes == null && (stagedFile == null || !stagedFile.isFile || stagedFile.length() <= 0L)) {
                return false
            }

            val handle = PlaybackHandle(initialVolume = volume)
            synchronized(bridgeLock) {
                val _ = activeHandles.put(token, handle)
            }

            val job = scope.launch(Dispatchers.IO) {
                var audioTrack: AudioTrack? = null
                try {
                    if (handle.stopped.get() || !isActive) return@launch
                    val mono = OggVorbisPcmDecoder.decode(bytes, stagedFile)
                    if (mono == null || mono.isEmpty() || handle.stopped.get() || !isActive) {
                        return@launch
                    }

                    val minBufBytes = AudioTrack.getMinBufferSize(
                        BinauralHrtfMixer.SAMPLE_RATE_HZ,
                        AudioFormat.CHANNEL_OUT_STEREO,
                        AudioFormat.ENCODING_PCM_16BIT,
                    ).coerceAtLeast(CHUNK_MONO_FRAMES * STEREO_FRAME_BYTES)
                    val bufferBytes = maxOf(minBufBytes, CHUNK_MONO_FRAMES * STEREO_FRAME_BYTES * 2)

                    val attrs = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    val format = AudioFormat.Builder()
                        .setSampleRate(BinauralHrtfMixer.SAMPLE_RATE_HZ)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .build()
                    val created = AudioTrack.Builder()
                        .setAudioAttributes(attrs)
                        .setAudioFormat(format)
                        .setTransferMode(AudioTrack.MODE_STREAM)
                        .setBufferSizeInBytes(bufferBytes)
                        .build()
                    audioTrack = created

                    if (handle.stopped.get() || !isActive) {
                        return@launch
                    }
                    handle.track.set(created)
                    val _ = created.setVolume(handle.volume.get())
                    created.play()

                    val stereoChunk = ShortArray(CHUNK_MONO_FRAMES * 2)
                    var offset = 0
                    while (offset < mono.size && !handle.stopped.get() && isActive) {
                        val frames = minOf(CHUNK_MONO_FRAMES, mono.size - offset)
                        for (i in 0 until frames) {
                            val sample = (mono[offset + i].coerceIn(-1f, 1f) * 32767f)
                                .toInt()
                                .coerceIn(-32767, 32767)
                                .toShort()
                            stereoChunk[i * 2] = sample
                            stereoChunk[i * 2 + 1] = sample
                        }
                        val written = created.write(stereoChunk, 0, frames * 2, AudioTrack.WRITE_BLOCKING)
                        if (written < 0) break
                        offset += frames
                    }

                    if (!handle.stopped.get() && isActive) {
                        val bufferDrainMs = (bufferBytes.toLong() * 1000L) /
                            (BinauralHrtfMixer.SAMPLE_RATE_HZ.toLong() * STEREO_FRAME_BYTES)
                        delay((bufferDrainMs + 40L).coerceIn(40L, 500L))
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Treated as completion so controller releases focus cleanly.
                } finally {
                    synchronized(bridgeLock) {
                        if (activeHandles[token] === handle) {
                            val _ = activeHandles.remove(token)
                        }
                    }
                    val trackToRelease = handle.track.getAndSet(null) ?: audioTrack
                    if (trackToRelease != null) {
                        val _ = runCatching { trackToRelease.pause() }
                        val _ = runCatching { trackToRelease.flush() }
                        val _ = runCatching { trackToRelease.stop() }
                        val _ = runCatching { trackToRelease.release() }
                    }
                    if (!handle.stopped.get()) {
                        onCompleted()
                    }
                }
            }
            synchronized(bridgeLock) {
                if (activeHandles[token] === handle && !handle.stopped.get()) {
                    handle.job = job
                } else {
                    job.cancel()
                }
            }
            return true
        }

        override fun setVolume(
            token: Long,
            volume: Float,
        ) {
            val clamped = volume.coerceIn(0f, 1f)
            val handle = synchronized(bridgeLock) { activeHandles[token] } ?: return
            handle.volume.set(clamped)
            handle.track.get()?.let { track ->
                val _ = runCatching { track.setVolume(clamped) }
            }
        }

        override fun stop(token: Long) {
            val handle = synchronized(bridgeLock) { activeHandles.remove(token) } ?: return
            handle.stopped.set(true)
            handle.job?.cancel()
            val track = handle.track.getAndSet(null)
            if (track != null) {
                val _ = runCatching { track.pause() }
                val _ = runCatching { track.flush() }
                val _ = runCatching { track.stop() }
                val _ = runCatching { track.release() }
            }
        }

        private companion object {
            const val CHUNK_MONO_FRAMES: Int = 2048
            const val STEREO_FRAME_BYTES: Int = 4
        }
    }
}
