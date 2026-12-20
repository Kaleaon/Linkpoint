package app.linkpoint.viewer.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.util.Log
import app.linkpoint.core.BackgroundPowerProfile
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.audio.ActiveSoundInfo
import app.linkpoint.core.audio.BinauralHrtfMixer
import app.linkpoint.core.audio.Listener
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.audio.SoundHistoryEntry
import app.linkpoint.core.audio.SoundScene
import app.linkpoint.core.cache.PurgeResult
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.RegionInfo
import app.linkpoint.core.scene.GriefGuardCoordinator
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.voice.SlData
import app.linkpoint.core.voice.VoiceSessionState
import app.linkpoint.viewer.voice.VoiceAudioRoutingState
import app.linkpoint.viewer.world.StereoPcmRingBuffer
import app.linkpoint.viewer.world.VideoAudioPcmTap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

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
    maxPcmCacheBytes: Long = AndroidSoundBackend.DEFAULT_MAX_PCM_CACHE_BYTES,
    private val headTrackingHub: HeadTrackingHub? = null,
    private val voiceAudioRoutingState: StateFlow<VoiceAudioRoutingState>? = null,
    private val blacklistedSoundIds: () -> Set<UUID> = { emptySet() },
    private val quarantinedObjectAndOwnerIds: () -> Set<UUID> = { emptySet() },
    private val muteNonHud3dSounds: () -> Boolean = { false },
    private val policyGate: SystemAudioPolicyGate? = null,
    private val audioFocusCoordinator: AppAudioFocusCoordinator? = null,
    private val isAppInForeground: () -> Boolean = { true },
    private val isVoiceOrRingingActive: () -> Boolean = { false },
) {
    private val backend = AndroidSoundBackend(
        context = context,
        sounds = sounds,
        cacheDir = soundStageDir ?: File(context.cacheDir, "sounds"),
        maxPcmCacheBytes = maxPcmCacheBytes,
        headTrackingHub = headTrackingHub,
    )
    private val scene = SoundScene(
        backend = backend,
        assets = sounds,
        mutedIds = { session.mutedIds.value },
        blacklistedSoundIds = blacklistedSoundIds,
        localAvatarId = { session.selfId },
        quarantinedObjectAndOwnerIds = quarantinedObjectAndOwnerIds,
        muteNonHud3dSounds = muteNonHud3dSounds,
    )

    fun setGriefGuard(coordinator: GriefGuardCoordinator?) {
        scene.griefGuard = coordinator
    }
    private val _playing = MutableStateFlow(0)

    /** How many 3D sound channels are playing right now. */
    val playing: StateFlow<Int> = _playing.asStateFlow()

    private val _activeSources = MutableStateFlow<List<ActiveSoundInfo>>(emptyList())

    /** Live list of audible 3D sound sources (for SoundScreen monitoring & 1-tap object mute). */
    val activeSources: StateFlow<List<ActiveSoundInfo>> = _activeSources.asStateFlow()

    private val _radarBlips = MutableStateFlow<List<SoundRadarBlip>>(emptyList())

    /**
     * Bounded, decayed list of listener-relative directional radar blips merging nearby 3D sound
     * emitters and active remote voice speakers for the peripheral 3D HUD radar ring.
     */
    val radarBlips: StateFlow<List<SoundRadarBlip>> = _radarBlips.asStateFlow()

    private val radarTracker = SoundRadarTracker()

    @Volatile private var radarOverlaySuppressed: Boolean = false

    private val _soundHistory = MutableStateFlow<List<SoundHistoryEntry>>(emptyList())

    /** Bounded rolling history of recent and active 3D sound events (frozen while [logPaused] is true). */
    val soundHistory: StateFlow<List<SoundHistoryEntry>> = _soundHistory.asStateFlow()

    private val _logPaused = MutableStateFlow(false)

    /** When true, freezes UI updates to [soundHistory] while active 3D audio playback continues normally. */
    val logPaused: StateFlow<Boolean> = _logPaused.asStateFlow()

    /** Live Android 13+ Spatializer and head-tracking earbud status. */
    val spatializerStatus: StateFlow<SpatializerStatus> = backend.spatializerStatus

    @Volatile private var cameraPos: Vec3? = null

    @Volatile private var cameraForward: Vec3? = null

    @Volatile private var avatarPos: Vec3? = null

    @Volatile private var headDeltaQx: Float = 0f

    @Volatile private var headDeltaQy: Float = 0f

    @Volatile private var headDeltaQz: Float = 0f

    @Volatile private var headDeltaQw: Float = 1f

    private val stereoPanTestJob = AtomicReference<Job?>(null)
    private val stereoPanTestFocusCleanup = AtomicReference<(() -> Unit)?>(null)

    private val headTrackingListener: (Float, Float, Float, Float) -> Unit = { qx, qy, qz, qw ->
        headDeltaQx = qx
        headDeltaQy = qy
        headDeltaQz = qz
        headDeltaQw = qw
    }

    internal val maxPcmCacheBytes: Long get() = backend.maxPcmCacheBytes

    fun updateCacheLimits(maxPcmCacheBytes: Long) {
        backend.updateCacheLimits(maxPcmCacheBytes)
    }

    fun trimMemory(aggressive: Boolean) {
        backend.trimMemory(aggressive)
    }

    /**
     * Opens a non-blocking 44.1 kHz stereo PCM tap fed from [AndroidSoundBackend]'s binaural
     * render loop via a bounded [StereoPcmRingBuffer]. Closing the returned tap detaches it.
     */
    fun openWorldAudioPcmTap(
        capacityFrames: Int = StereoPcmRingBuffer.DEFAULT_CAPACITY_FRAMES,
    ): VideoAudioPcmTap {
        val ringBuffer = StereoPcmRingBuffer(
            capacityFrames = capacityFrames,
            channelCount = StereoPcmRingBuffer.STEREO_CHANNELS,
        )
        val detachHandle = backend.attachPcmTap { pcm, offset, sampleCount ->
            val _ = ringBuffer.offer(pcm, offset, sampleCount)
        }
        return object : VideoAudioPcmTap {
            override val sampleRateHz: Int = BinauralHrtfMixer.SAMPLE_RATE_HZ
            override val channelCount: Int = StereoPcmRingBuffer.STEREO_CHANNELS

            override fun drainInterleavedPcm16(
                dest: ShortArray,
                offset: Int,
                maxSamples: Int,
            ): Int = ringBuffer.drain(dest, offset, maxSamples)

            override fun close() {
                detachHandle.close()
                ringBuffer.clear()
            }
        }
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
        backend.onFinished = { channel ->
            scene.onChannelFinished(channel)
            if (!_logPaused.value) {
                _soundHistory.value = scene.soundHistory
            }
        }
        headTrackingHub?.addListener(headTrackingListener)
        scope.launch { session.soundEvents.collect { scene.onEvent(it) } }
        scope.launch {
            settings.collect { cfg ->
                scene.enabled = cfg.effectiveSoundOn
                scene.masterVolume = cfg.effectiveSoundVolume
                syncRadarTelemetryFlag(cfg)
                backend.setSpatialAudioEnabled(cfg.headTrackedSpatialAudio)
            }
        }
        if (headTrackingHub != null) {
            val headsetRouteFlow = (voiceAudioRoutingState ?: MutableStateFlow(VoiceAudioRoutingState()))
                .map { it.isHeadsetActive }
                .distinctUntilChanged()
            scope.launch {
                combine(
                    settings.map { it.headTrackedSpatialAudio }.distinctUntilChanged(),
                    session.voice.state,
                    session.voice.isSpatialChannel,
                    headsetRouteFlow,
                ) { headTrackEnabled, voiceState, spatialChannel, isHeadset ->
                    headTrackEnabled &&
                        voiceState == VoiceSessionState.CONNECTED &&
                        spatialChannel &&
                        isHeadset
                }.distinctUntilChanged().collect { wantVoiceHeadTracking ->
                    headTrackingHub.setConsumerActive(
                        HeadTrackingHub.CONSUMER_SPATIAL_VOICE,
                        wantVoiceHeadTracking,
                    )
                }
            }
        }
        // New region, new sounds: nothing from the old one should keep playing or fire late.
        scope.launch {
            session.region.map { it?.handle }.distinctUntilChanged().collect {
                scene.stopAll()
                _activeSources.value = emptyList()
                radarTracker.clear()
                _radarBlips.value = emptyList()
                _soundHistory.value = emptyList()
            }
        }
        scope.launch {
            runTickLoop(
                powerProfile = powerProfile,
                voiceState = session.voice.state,
                isSpatialChannel = session.voice.isSpatialChannel,
                onSuspend = {
                    cancelStereoPanTest()
                    scene.pause()
                    backend.suspend()
                    _playing.value = 0
                    _activeSources.value = emptyList()
                    radarTracker.clear()
                    _radarBlips.value = emptyList()
                    if (!_logPaused.value) {
                        _soundHistory.value = scene.soundHistory
                    }
                },
                onResume = {
                    backend.resume()
                    scene.resume()
                },
                onFullTick = {
                    try {
                        val region = session.region.value
                        val me = session.agentPosition.value
                        if (session.state.value != ConnectionState.CONNECTED || region == null || me == null) {
                            if (
                                _playing.value != 0 ||
                                _activeSources.value.isNotEmpty() ||
                                _radarBlips.value.isNotEmpty() ||
                                _soundHistory.value.isNotEmpty() ||
                                scene.soundHistory.isNotEmpty()
                            ) {
                                scene.stopAll()
                                _playing.value = 0
                                _activeSources.value = emptyList()
                                radarTracker.clear()
                                _radarBlips.value = emptyList()
                                _soundHistory.value = emptyList()
                            }
                            return@runTickLoop
                        }
                        val speakerPos = avatarPos ?: me
                        val listener = resolveListener(speakerPos)
                        scene.tick(listener, session.scene)
                        pushVoiceSpatial(region, speakerPos)
                        val activeSourcesSnapshot = scene.activeSources
                        _playing.value = scene.activeChannels
                        _activeSources.value = activeSourcesSnapshot
                        val radarActive = isRadarActive(settings.value)
                        _radarBlips.value = radarTracker.update(
                            nowMs = System.currentTimeMillis(),
                            listener = listener,
                            activeSources = activeSourcesSnapshot,
                            voiceParticipants = session.voice.participants.value,
                            scene = session.scene,
                            selfId = session.selfId,
                            mutedIds = session.mutedIds.value,
                            enabled = radarActive,
                        )
                        if (!_logPaused.value) {
                            _soundHistory.value = scene.soundHistory
                        }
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

    internal fun pushVoiceSpatial(region: RegionInfo, speakerPos: Vec3) {
        if (session.voice.state.value != VoiceSessionState.CONNECTED || !session.voice.isSpatialChannel.value) {
            return
        }
        val sp = SlData.GlobalPos.fromRegionHandle(region.handle, speakerPos.x, speakerPos.y, speakerPos.z)
        val sh = SlData.Heading.fromYaw(session.bodyYawRadians)
        val useCam = settings.value.earsAtCamera
        val camEye = cameraPos
        val camFwd = cameraForward
        val lp: SlData.GlobalPos
        val baseLh: SlData.Heading
        if (useCam && camEye != null && camFwd != null) {
            lp = SlData.GlobalPos.fromRegionHandle(region.handle, camEye.x, camEye.y, camEye.z)
            baseLh = SlData.Heading.fromForward(camFwd.x, camFwd.y, camFwd.z)
        } else {
            lp = sp
            baseLh = sh
        }
        val applyHeadTracking = shouldApplyVoiceHeadTracking(
            headTrackedSpatialAudioEnabled = settings.value.headTrackedSpatialAudio,
            headTrackerSensorActive = headTrackingHub?.status?.value?.sensorAvailable == true,
            voiceRouteIsHeadset = voiceAudioRoutingState?.value?.isHeadsetActive == true,
        )
        val lh = composeListenerHeading(
            baseHeading = baseLh,
            headQx = headDeltaQx,
            headQy = headDeltaQy,
            headQz = headDeltaQz,
            headQw = headDeltaQw,
            applyHeadTracking = applyHeadTracking,
        )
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
     * audio bus ([AudioAttributes.USAGE_MEDIA]), gated on [AudioSettings.effectiveSoundOn],
     * foreground state, active voice/ringing suppression, [SystemAudioPolicyGate.allowsTonePreview],
     * and transient tone preview focus via [AppAudioFocusCoordinator], scaled by
     * [AudioSettings.effectiveSoundVolume].
     */
    fun playStereoPanTest() {
        val _ = playStereoPanTest(
            cfg = settings.value,
            scope = scope,
            activeJob = stereoPanTestJob,
            policyGate = policyGate,
            audioFocusCoordinator = audioFocusCoordinator,
            isAppInForeground = isAppInForeground,
            isVoiceOrRingingActive = isVoiceOrRingingActive,
            activeFocusCleanup = stereoPanTestFocusCleanup,
            playPcm = ::playStereoPcmMedia,
        )
    }

    /** Stops any active stereo pan test playback and releases its transient tone preview focus. */
    fun cancelStereoPanTest() {
        cancelStereoPanTest(stereoPanTestJob, stereoPanTestFocusCleanup)
    }

    private suspend fun playStereoPcmMedia(pcm: ShortArray) = withContext(Dispatchers.IO) {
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
            delay(durationMs + 80L)
        } finally {
            val _ = runCatching { track.stop() }
            val _ = runCatching { track.release() }
        }
    }

    /** Total bytes currently occupied by staged `.ogg` files on disk. */
    fun stagedBytesUsed(): Long = backend.stagedBytesUsed()

    internal fun currentCacheDirectory(): File = backend.currentCacheDir()

    /** Reclaim oldest inactive staged `.ogg` files until at least [bytesToFree] bytes are freed. */
    fun reclaimStagedBytes(bytesToFree: Long): PurgeResult = backend.reclaimStagedBytes(bytesToFree)

    /** Freezes or resumes UI updates to [soundHistory] without affecting active audio playback. */
    fun setLogPaused(paused: Boolean) {
        _logPaused.value = paused
        if (!paused) {
            _soundHistory.value = scene.soundHistory
        }
    }

    /** Stops active playback matching [soundId] without clearing the recorded sound history log. */
    fun stopSound(soundId: UUID) {
        scene.stopSound(soundId)
        _playing.value = scene.activeChannels
        _activeSources.value = scene.activeSources
        if (!_logPaused.value) {
            _soundHistory.value = scene.soundHistory
        }
    }

    /**
     * Suppresses peripheral radar telemetry and clears active radar blips when the 3D HUD radar
     * is hidden (for example in Zen mode, 360 capture, or docked full-viewport tool sheets).
     */
    fun setRadarOverlaySuppressed(suppressed: Boolean) {
        if (radarOverlaySuppressed == suppressed) return
        radarOverlaySuppressed = suppressed
        syncRadarTelemetryFlag(settings.value)
    }

    private fun isRadarActive(cfg: AudioSettings): Boolean = cfg.isSoundRadarActive && !radarOverlaySuppressed

    private fun syncRadarTelemetryFlag(cfg: AudioSettings) {
        val active = isRadarActive(cfg)
        scene.telemetryEnabled = active
        if (!active) {
            radarTracker.clear()
            _radarBlips.value = emptyList()
        }
    }

    /** Stops all active 3D sound channels without clearing the recorded sound history log. */
    fun stopAllSounds() {
        scene.stopActiveSounds()
        _playing.value = scene.activeChannels
        _activeSources.value = scene.activeSources
        radarTracker.clear()
        _radarBlips.value = emptyList()
        if (!_logPaused.value) {
            _soundHistory.value = scene.soundHistory
        }
    }

    /** Switch staged sound directory and flush in-memory SoundPool samples while preserving previous grid staged files. */
    fun switchCacheDirectory(newDir: File) {
        scene.stopAll()
        _playing.value = 0
        _activeSources.value = emptyList()
        radarTracker.clear()
        _radarBlips.value = emptyList()
        _soundHistory.value = emptyList()
        backend.resetForGridSwitch(newDir = newDir, clearOldDir = false)
    }

    /** Stop active 3D sounds, unload SoundPool samples, and delete staged Ogg files for the current grid. */
    fun clearStagedSounds() {
        scene.stopAll()
        _playing.value = 0
        _activeSources.value = emptyList()
        radarTracker.clear()
        _radarBlips.value = emptyList()
        _soundHistory.value = emptyList()
        backend.clearStagedSounds()
    }

    fun release() {
        cancelStereoPanTest()
        headTrackingHub?.setConsumerActive(HeadTrackingHub.CONSUMER_SPATIAL_VOICE, false)
        headTrackingHub?.removeListener(headTrackingListener)
        scene.stopAll()
        backend.release()
    }

    internal companion object {
        const val TAG = "SoundController"
        const val TICK_MS = 100L
        const val STEREO_TEST_SAMPLE_RATE = 44_100

        internal fun shouldApplyVoiceHeadTracking(
            headTrackedSpatialAudioEnabled: Boolean,
            headTrackerSensorActive: Boolean,
            voiceRouteIsHeadset: Boolean,
        ): Boolean = headTrackedSpatialAudioEnabled && headTrackerSensorActive && voiceRouteIsHeadset

        internal fun composeListenerHeading(
            baseHeading: SlData.Heading,
            headQx: Float,
            headQy: Float,
            headQz: Float,
            headQw: Float,
            applyHeadTracking: Boolean,
        ): SlData.Heading {
            if (!applyHeadTracking) return baseHeading
            if (!headQx.isFinite() || !headQy.isFinite() || !headQz.isFinite() || !headQw.isFinite()) {
                return baseHeading
            }
            val hNorm = sqrt(headQx * headQx + headQy * headQy + headQz * headQz + headQw * headQw)
            if (hNorm <= 1e-5f) return baseHeading
            val hx = headQx / hNorm
            val hy = headQy / hNorm
            val hz = headQz / hNorm
            val hw = headQw / hNorm

            val bx = baseHeading.x / 100f
            val by = baseHeading.y / 100f
            val bz = baseHeading.z / 100f
            val bw = baseHeading.w / 100f
            val bNorm = sqrt(bx * bx + by * by + bz * bz + bw * bw)
            if (bNorm <= 1e-5f) return baseHeading
            val nbx = bx / bNorm
            val nby = by / bNorm
            val nbz = bz / bNorm
            val nbw = bw / bNorm

            // Hamilton product q_world = q_base * q_head_delta
            val rx = nbw * hx + nbx * hw + nby * hz - nbz * hy
            val ry = nbw * hy - nbx * hz + nby * hw + nbz * hx
            val rz = nbw * hz + nbx * hy - nby * hx + nbz * hw
            val rw = nbw * hw - nbx * hx - nby * hy - nbz * hz
            val rNorm = sqrt(rx * rx + ry * ry + rz * rz + rw * rw)
            if (rNorm <= 1e-5f) return baseHeading
            return SlData.Heading(
                x = ((rx / rNorm) * 100f).roundToInt(),
                y = ((ry / rNorm) * 100f).roundToInt(),
                z = ((rz / rNorm) * 100f).roundToInt(),
                w = ((rw / rNorm) * 100f).roundToInt(),
            )
        }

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
            onSuspend: () -> Unit = {},
            onResume: () -> Unit = {},
            onFullTick: () -> Unit,
            onVoiceSpatialTick: () -> Unit,
        ) {
            val activeGate = combine(powerProfile, voiceState, isSpatialChannel) { profile, vs, spatial ->
                profile.spatialAudioTickEnabled || (vs == VoiceSessionState.CONNECTED && spatial)
            }
            var suspended = false
            while (currentCoroutineContext().isActive) {
                val profile = powerProfile.value
                if (!profile.spatialAudioTickEnabled && !suspended) {
                    suspended = true
                    onSuspend()
                } else if (profile.spatialAudioTickEnabled && suspended) {
                    suspended = false
                    onResume()
                }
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

        internal fun cancelStereoPanTest(
            activeJob: AtomicReference<Job?>,
            activeFocusCleanup: AtomicReference<(() -> Unit)?>? = null,
        ) {
            activeJob.getAndSet(null)?.cancel()
            activeFocusCleanup?.getAndSet(null)?.invoke()
        }

        internal fun playStereoPanTest(
            cfg: AudioSettings,
            scope: CoroutineScope,
            activeJob: AtomicReference<Job?>? = null,
            dispatcher: CoroutineDispatcher = Dispatchers.Default,
            policyGate: SystemAudioPolicyGate? = null,
            audioFocusCoordinator: AppAudioFocusCoordinator? = null,
            isAppInForeground: () -> Boolean = { true },
            isVoiceOrRingingActive: () -> Boolean = { false },
            activeFocusCleanup: AtomicReference<(() -> Unit)?>? = null,
            playPcm: suspend (ShortArray) -> Unit,
        ): Job? {
            if (activeJob != null) {
                cancelStereoPanTest(activeJob, activeFocusCleanup)
            } else {
                activeFocusCleanup?.getAndSet(null)?.invoke()
            }
            val vol = cfg.effectiveSoundVolume
            if (!cfg.effectiveSoundOn || vol <= 0.001f) {
                return null
            }
            if (!isAppInForeground()) {
                return null
            }
            if (isVoiceOrRingingActive()) {
                return null
            }
            if (policyGate != null && !policyGate.allowsTonePreview()) {
                return null
            }

            val focusReleased = AtomicBoolean(false)
            val cancelledByFocusOrStop = AtomicBoolean(false)
            val currentJob = AtomicReference<Job?>(null)
            var cleanupCallback: (() -> Unit)? = null
            var focusOwner: Any? = null

            fun abandonFocus(
                externalLoss: Boolean = false,
                transientExternalLoss: Boolean = false,
            ) {
                val owner = focusOwner ?: return
                val coordinator = audioFocusCoordinator ?: return
                if (!focusReleased.compareAndSet(false, true)) return
                cleanupCallback?.let { cb ->
                    val _ = activeFocusCleanup?.compareAndSet(cb, null)
                }
                coordinator.abandonTonePreviewFocus(
                    owner = owner,
                    externalLoss = externalLoss,
                    transientExternalLoss = transientExternalLoss,
                )
            }

            if (audioFocusCoordinator != null) {
                val owner = Any()
                focusOwner = owner
                val focusResult = audioFocusCoordinator.requestTonePreviewFocus(owner) { change ->
                    when (change) {
                        AudioManager.AUDIOFOCUS_LOSS -> {
                            cancelledByFocusOrStop.set(true)
                            currentJob.get()?.let { j ->
                                val _ = activeJob?.compareAndSet(j, null)
                                j.cancel()
                            }
                            abandonFocus(externalLoss = true)
                        }

                        AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                            cancelledByFocusOrStop.set(true)
                            currentJob.get()?.let { j ->
                                val _ = activeJob?.compareAndSet(j, null)
                                j.cancel()
                            }
                            abandonFocus(externalLoss = false, transientExternalLoss = true)
                        }
                    }
                }
                if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                    return null
                }
                if (cancelledByFocusOrStop.get()) {
                    abandonFocus()
                    return null
                }
                val cb: () -> Unit = {
                    cancelledByFocusOrStop.set(true)
                    abandonFocus()
                }
                cleanupCallback = cb
                activeFocusCleanup?.getAndSet(cb)?.invoke()
            }

            val job = scope.launch(dispatcher, start = CoroutineStart.LAZY) {
                try {
                    val pcm = synthesizeStereoPanTest(vol)
                    playPcm(pcm)
                } catch (err: CancellationException) {
                    throw err
                } catch (err: Exception) {
                    val _ = Log.w(TAG, "Stereo pan test failed: ${err.message}")
                }
            }
            currentJob.set(job)
            val _ = job.invokeOnCompletion {
                val _ = activeJob?.compareAndSet(job, null)
                abandonFocus()
            }
            if (cancelledByFocusOrStop.get()) {
                job.cancel()
                abandonFocus()
                return null
            }
            if (activeJob != null) {
                activeJob.getAndSet(job)?.cancel()
            }
            if (cancelledByFocusOrStop.get()) {
                val _ = activeJob?.compareAndSet(job, null)
                job.cancel()
                abandonFocus()
                return null
            }
            val _ = job.start()
            return job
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
