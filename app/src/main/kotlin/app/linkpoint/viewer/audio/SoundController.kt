package app.linkpoint.viewer.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import app.linkpoint.core.BackgroundPowerProfile
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.audio.ActiveSoundInfo
import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.audio.SoundScene
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.voice.SlData
import app.linkpoint.core.voice.VoiceSessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.PI
import kotlin.math.sin

/**
 * Connects the session to the speakers: feeds simulator sound events to a [SoundScene], re-places
 * every 3D sound relative to the camera or avatar ten times a second, respects the resident's
 * mute list and mixer settings, and exposes active nearby sound sources for diagnostics & muting.
 */
class SoundController(
    context: Context,
    private val session: ViewerSession,
    sounds: SoundFetcher,
    private val scope: CoroutineScope,
    private val settings: StateFlow<AudioSettings>,
    soundStageDir: File? = null,
    private val powerProfile: StateFlow<BackgroundPowerProfile> = session.powerProfile,
) {
    private val backend = AndroidSoundBackend(
        context = context,
        sounds = sounds,
        cacheDir = soundStageDir ?: File(context.cacheDir, "sounds"),
    )
    private val scene = SoundScene(
        backend = backend,
        assets = sounds,
        mutedIds = { session.mutedIds.value },
    )
    private val _playing = MutableStateFlow(0)

    /** How many 3D sound channels are playing right now. */
    val playing: StateFlow<Int> = _playing.asStateFlow()

    private val _activeSources = MutableStateFlow<List<ActiveSoundInfo>>(emptyList())

    /** Live list of audible 3D sound sources (for SoundScreen monitoring & 1-tap object mute). */
    val activeSources: StateFlow<List<ActiveSoundInfo>> = _activeSources.asStateFlow()

    /** Live Android 13+ Spatializer and head-tracking earbud status. */
    val spatializerStatus: StateFlow<SpatializerStatus> = backend.spatializerStatus

    @Volatile private var cameraPos: Vec3? = null

    @Volatile private var cameraForward: Vec3? = null

    @Volatile private var avatarPos: Vec3? = null

    fun trimMemory(aggressive: Boolean) {
        backend.trimMemory(aggressive)
    }

    /**
     * Updated by [app.linkpoint.viewer.world.WorldRenderer] / [app.linkpoint.viewer.world.gles.GlesWorldRenderer]
     * so Ears-at-Camera 3D object audio and WebRTC spatial voice track the active 3D view and avatar.
     */
    fun updateCameraPose(eye: Vec3, lookAt: Vec3, avatarPosition: Vec3? = null) {
        cameraPos = eye
        val dir = lookAt - eye
        val len = dir.length()
        if (len > 1e-4f) {
            cameraForward = dir * (1f / len)
        }
        if (avatarPosition != null) {
            avatarPos = avatarPosition
        }
        if (session.state.value != ConnectionState.CONNECTED) return
        val region = session.region.value ?: return
        val speakerPos = avatarPosition ?: avatarPos ?: session.agentPosition.value ?: return
        pushVoiceSpatial(region, speakerPos)
    }

    init {
        backend.onFinished = scene::onChannelFinished
        scope.launch { session.soundEvents.collect { scene.onEvent(it) } }
        scope.launch {
            settings.collect { cfg ->
                scene.enabled = cfg.effectiveSoundOn
                scene.masterVolume = cfg.effectiveSoundVolume
                backend.setSpatialAudioEnabled(cfg.headTrackedSpatialAudio)
            }
        }
        // New region, new sounds: nothing from the old one should keep playing or fire late.
        scope.launch {
            session.region.map { it?.handle }.distinctUntilChanged().collect {
                scene.stopAll()
                _activeSources.value = emptyList()
            }
        }
        scope.launch {
            runTickLoop(
                powerProfile = powerProfile,
                voiceState = session.voice.state,
                isSpatialChannel = session.voice.isSpatialChannel,
                onFullTick = {
                    try {
                        val region = session.region.value
                        val me = session.agentPosition.value
                        if (session.state.value != ConnectionState.CONNECTED || region == null || me == null) {
                            if (_playing.value != 0 || _activeSources.value.isNotEmpty()) {
                                scene.stopAll()
                                _playing.value = 0
                                _activeSources.value = emptyList()
                            }
                            return@runTickLoop
                        }
                        val speakerPos = avatarPos ?: me
                        val listener = resolveListener(speakerPos)
                        scene.tick(listener, session.scene)
                        pushVoiceSpatial(region, speakerPos)
                        _playing.value = scene.activeChannels
                        _activeSources.value = scene.activeSources
                    } catch (e: Exception) {
                        Log.w(TAG, "Sound tick failed: ${e.message}")
                    }
                },
                onVoiceSpatialTick = {
                    try {
                        val region = session.region.value
                        val me = session.agentPosition.value
                        if (session.state.value != ConnectionState.CONNECTED || region == null || me == null) {
                            return@runTickLoop
                        }
                        val speakerPos = avatarPos ?: me
                        pushVoiceSpatial(region, speakerPos)
                    } catch (e: Exception) {
                        Log.w(TAG, "Background voice spatial tick failed: ${e.message}")
                    }
                },
            )
        }
    }

    private fun pushVoiceSpatial(region: RegionInfo, speakerPos: Vec3) {
        if (session.voice.state.value != VoiceSessionState.CONNECTED || !session.voice.isSpatialChannel.value) {
            return
        }
        val sp = SlData.GlobalPos.fromRegionHandle(region.handle, speakerPos.x, speakerPos.y, speakerPos.z)
        val sh = SlData.Heading.fromYaw(session.bodyYawRadians)
        val useCam = settings.value.earsAtCamera
        val camEye = cameraPos
        val camFwd = cameraForward
        val lp: SlData.GlobalPos
        val lh: SlData.Heading
        if (useCam && camEye != null && camFwd != null) {
            lp = SlData.GlobalPos.fromRegionHandle(region.handle, camEye.x, camEye.y, camEye.z)
            lh = SlData.Heading.fromForward(camFwd.x, camFwd.y, camFwd.z)
        } else {
            lp = sp
            lh = sh
        }
        session.voice.updateSpatial(sp, sh, lp, lh)
    }

    private fun resolveListener(avatarPos: Vec3): Listener {
        val useCam = settings.value.earsAtCamera
        val camEye = cameraPos
        val camFwd = cameraForward
        return if (useCam && camEye != null && camFwd != null) {
            Listener(position = camEye, forward = camFwd)
        } else {
            Listener.atYaw(avatarPos, session.bodyYawRadians)
        }
    }

    /**
     * Plays a warm 440 -> 660 Hz stereo sweep panning Left -> Center -> Right on the 3D spatial
     * audio bus ([AudioAttributes.USAGE_MEDIA]), gated on [AudioSettings.effectiveSoundOn] and
     * scaled by [AudioSettings.effectiveSoundVolume].
     */
    fun playStereoPanTest() {
        playStereoPanTest(settings.value, scope, ::playStereoPcmMedia)
    }

    private fun playStereoPcmMedia(pcm: ShortArray) {
        val byteLen = pcm.size * 2
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(STEREO_TEST_SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val track = AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(byteLen)
            .build()
        try {
            val _ = track.write(pcm, 0, pcm.size)
            track.play()
            val durationMs = (pcm.size / 2) * 1000L / STEREO_TEST_SAMPLE_RATE
            Thread.sleep(durationMs + 80L)
        } finally {
            val _ = runCatching { track.stop() }
            val _ = runCatching { track.release() }
        }
    }

    /** Switch staged sound directory and flush in-memory SoundPool samples when changing grids. */
    fun switchCacheDirectory(newDir: File) {
        scene.stopAll()
        _playing.value = 0
        _activeSources.value = emptyList()
        backend.resetForGridSwitch(newDir = newDir, clearOldDir = false)
    }

    /** Stop active 3D sounds, unload SoundPool samples, and delete staged Ogg files for the current grid. */
    fun clearStagedSounds() {
        scene.stopAll()
        _playing.value = 0
        _activeSources.value = emptyList()
        backend.clearStagedSounds()
    }

    fun release() {
        scene.stopAll()
        backend.release()
    }

    internal companion object {
        const val TAG = "SoundController"
        const val TICK_MS = 100L
        const val STEREO_TEST_SAMPLE_RATE = 44_100

        /**
         * Power-aware tick loop for 3D audio and spatial voice:
         * - Foreground (`spatialAudioTickEnabled == true`): runs [onFullTick] every [foregroundTickMs].
         * - Background-paused with an active spatial voice call: runs low-overhead [onVoiceSpatialTick]
         *   every [BackgroundPowerProfile.backgroundVoiceSpatialTickMs] without running 3D object ticks.
         * - Background-paused without spatial voice: suspends with zero timer wakeups until either
         *   foreground resumes or a spatial voice call connects.
         */
        internal suspend fun runTickLoop(
            powerProfile: StateFlow<BackgroundPowerProfile>,
            voiceState: StateFlow<VoiceSessionState>,
            isSpatialChannel: StateFlow<Boolean>,
            foregroundTickMs: Long = TICK_MS,
            onFullTick: () -> Unit,
            onVoiceSpatialTick: () -> Unit,
        ) {
            val activeGate = combine(powerProfile, voiceState, isSpatialChannel) { profile, vs, spatial ->
                profile.spatialAudioTickEnabled || (vs == VoiceSessionState.CONNECTED && spatial)
            }
            while (currentCoroutineContext().isActive) {
                val profile = powerProfile.value
                val spatialVoice = voiceState.value == VoiceSessionState.CONNECTED && isSpatialChannel.value
                when {
                    profile.spatialAudioTickEnabled -> {
                        val leftForeground = withTimeoutOrNull(foregroundTickMs) {
                            powerProfile.first { !it.spatialAudioTickEnabled }
                        } != null
                        if (leftForeground) continue
                        onFullTick()
                    }

                    spatialVoice -> {
                        val modeChanged = withTimeoutOrNull(profile.backgroundVoiceSpatialTickMs) {
                            combine(powerProfile, voiceState, isSpatialChannel) { p, vs, sp ->
                                p.spatialAudioTickEnabled || vs != VoiceSessionState.CONNECTED || !sp
                            }.first { it }
                        } != null
                        if (modeChanged) continue
                        onVoiceSpatialTick()
                    }

                    else -> {
                        val _ = activeGate.first { it }
                    }
                }
            }
        }

        internal fun playStereoPanTest(
            cfg: AudioSettings,
            scope: CoroutineScope,
            playPcm: (ShortArray) -> Unit,
        ) {
            val vol = cfg.effectiveSoundVolume
            if (!cfg.effectiveSoundOn || vol <= 0.001f) return
            val _ = scope.launch(Dispatchers.Default) {
                val _ = runCatching {
                    val pcm = synthesizeStereoPanTest(vol)
                    playPcm(pcm)
                }.onFailure { err ->
                    Log.w(TAG, "Stereo pan test failed: ${err.message}")
                }
            }
        }

        internal fun synthesizeStereoPanTest(volume: Float): ShortArray {
            val gain = (volume * 0.45f).coerceIn(0f, 0.7f)
            val frames = (STEREO_TEST_SAMPLE_RATE * 0.70).toInt()
            val out = ShortArray(frames * 2)
            for (i in 0 until frames) {
                val t = i.toDouble() / STEREO_TEST_SAMPLE_RATE
                val progress = i.toDouble() / frames
                val freq = 440.0 + 220.0 * progress
                val env = minOf(1.0, t / 0.02) * minOf(1.0, (0.70 - t) / 0.08)
                val wave = sin(2.0 * PI * freq * t) * env * gain * 32767.0
                val leftW = (1.0 - progress).coerceIn(0.0, 1.0)
                val rightW = progress.coerceIn(0.0, 1.0)
                out[i * 2] = (wave * leftW).toInt().coerceIn(-32767, 32767).toShort()
                out[i * 2 + 1] = (wave * rightW).toInt().coerceIn(-32767, 32767).toShort()
            }
            return out
        }
    }
}
