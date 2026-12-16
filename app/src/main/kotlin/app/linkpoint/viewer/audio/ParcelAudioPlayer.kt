package app.linkpoint.viewer.audio

import android.content.Context
import androidx.media3.session.MediaSession
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.MediaState
import app.linkpoint.core.model.ParcelMedia
import app.linkpoint.viewer.MemoryBudgetProfile
import app.linkpoint.viewer.R
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.StreamingCacheController
import app.linkpoint.viewer.media.ActiveExoPlayerRegistry
import app.linkpoint.viewer.media.MediaPlayerFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Resident-controlled override for parcel audio-only media playback so the user can always
 * halt simulator-started media (`ParcelMediaCommandMessage`) in one tap (WCAG 2.2 SC 1.4.2 / 4.1.2).
 */
enum class MediaUserOverride {
    /** Follow the simulator's `ParcelMediaCommandMessage` state (`PLAY`/`LOOP`/`PAUSE`/`STOP`). */
    FOLLOW_SIMULATOR,

    /** Resident explicitly requested playback even while the simulator state is stopped/paused. */
    FORCE_PLAY,

    /** Resident explicitly stopped playback, overriding simulator `PLAY`/`LOOP` until reset or resumed. */
    FORCE_STOP,
}

/** Pure state-transition rules for [ParcelAudioPlayer] media overrides, shared with JVM unit tests. */
internal object ParcelMediaOverrideLogic {
    fun reconcileOverride(
        currentOverride: MediaUserOverride,
        previousMediaUrl: String?,
        currentMediaUrl: String?,
        simulatorState: MediaState,
    ): MediaUserOverride {
        if (previousMediaUrl != currentMediaUrl) {
            return MediaUserOverride.FOLLOW_SIMULATOR
        }
        if (currentOverride == MediaUserOverride.FORCE_STOP && simulatorState == MediaState.STOPPED) {
            return MediaUserOverride.FOLLOW_SIMULATOR
        }
        return currentOverride
    }

    fun shouldPlayMedia(
        connected: Boolean,
        mediaOn: Boolean,
        hasAudioMedia: Boolean,
        simulatorState: MediaState,
        override: MediaUserOverride,
        meteredBlocked: Boolean = false,
    ): Boolean {
        if (meteredBlocked || !connected || !mediaOn || !hasAudioMedia) return false
        return when (override) {
            MediaUserOverride.FOLLOW_SIMULATOR -> simulatorState == MediaState.PLAYING
            MediaUserOverride.FORCE_PLAY -> true
            MediaUserOverride.FORCE_STOP -> false
        }
    }

    fun nextOverrideForToggle(
        currentlyPlaying: Boolean,
        simulatorState: MediaState,
    ): MediaUserOverride = if (currentlyPlaying) {
        if (simulatorState == MediaState.PLAYING) {
            MediaUserOverride.FORCE_STOP
        } else {
            MediaUserOverride.FOLLOW_SIMULATOR
        }
    } else {
        if (simulatorState == MediaState.PLAYING) {
            MediaUserOverride.FOLLOW_SIMULATOR
        } else {
            MediaUserOverride.FORCE_PLAY
        }
    }
}

/** What the Sound screen and HUD show for the parcel music stream and parcel media. */
data class ParcelAudioState(
    val musicUrl: String? = null,
    val customMusicUrl: String = "",
    val activeMusicUrl: String? = null,
    val music: StreamStatus = StreamStatus.IDLE,
    val musicMessage: String? = null,
    val musicMeta: StreamMeta = StreamMeta(),
    val media: ParcelMedia? = null,
    val mediaStatus: StreamStatus = StreamStatus.IDLE,
    val mediaMessage: String? = null,
    val mediaMeta: StreamMeta = StreamMeta(),
    /** Active resident override for parcel audio media playback. */
    val mediaOverride: MediaUserOverride = MediaUserOverride.FOLLOW_SIMULATOR,
    /** True when parcel audio media playback is currently wanted/active (either simulator-driven or user-started). */
    val mediaWanted: Boolean = false,
    /** True when automatic parcel music or audio media is currently held by the metered data saver gate. */
    val meteredPaused: Boolean = false,
    /** True when the resident explicitly chose to play parcel audio on a metered network for this session. */
    val meteredOverrideActive: Boolean = false,
) {
    /** True while parcel audio media is playing, buffering, or actively commanded to play. */
    val isMediaPlaying: Boolean
        get() = mediaWanted || mediaStatus == StreamStatus.PLAYING || mediaStatus == StreamStatus.PREPARING

    val isAnyStreamActive: Boolean
        get() = music == StreamStatus.PLAYING || music == StreamStatus.PREPARING ||
            mediaStatus == StreamStatus.PLAYING || mediaStatus == StreamStatus.PREPARING

    val nowPlayingBanner: String?
        get() = musicMeta.nowPlaying
            ?: musicMeta.station
            ?: mediaMeta.nowPlaying
            ?: mediaMeta.station
}

/**
 * Manages the parcel's two internet audio streams using Jetpack Media3 ([StreamPlayer]):
 *  - **music**: the parcel's music stream URL (or an optional resident-supplied custom stream
 *    override that works both on-parcel and offline/pre-login for radio streaming).
 *  - **media**: the parcel media when it is audio-only, controlled by simulator
 *    `ParcelMediaCommandMessage` or resident Play/Stop override.
 */
class ParcelAudioPlayer(
    context: Context,
    private val session: ViewerSession,
    private val prefs: Prefs,
    private val scope: CoroutineScope,
    private val settings: StateFlow<AudioSettings>,
    cacheController: StreamingCacheController? = null,
    private val audioFocusCoordinator: AppAudioFocusCoordinator? = null,
    private val dataSaverActive: StateFlow<Boolean> = MutableStateFlow(false),
    mediaPlayerFactory: MediaPlayerFactory? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
) {
    private val appContext = context.applicationContext
    private val resolvedMediaPlayerFactory: MediaPlayerFactory = mediaPlayerFactory ?: MediaPlayerFactory(
        deviceTierProvider = { prefs.deviceTierDefaults.tier },
        memoryBudgetProvider = {
            MemoryBudgetProfile.forAndroidContext(
                context = appContext,
                vramBudgetMb = prefs.vramBudgetMb,
            )
        },
        registry = ActiveExoPlayerRegistry(),
    )
    private val _state = MutableStateFlow(ParcelAudioState(customMusicUrl = prefs.customMusicUrl))
    val state: StateFlow<ParcelAudioState> = _state
    private val mediaOverride = MutableStateFlow(MediaUserOverride.FOLLOW_SIMULATOR)
    private val customUrl = MutableStateFlow(prefs.customMusicUrl)
    private val userPaused = MutableStateFlow(false)
    private val stoppedMusicUrl = MutableStateFlow<String?>(null)
    private val meteredAudioOverride = MutableStateFlow(false)

    private val mediaSessionController = ParcelAudioMediaSessionController(
        context = appContext,
        onPlayCommand = ::playFromMediaControls,
        onPauseCommand = ::pauseFromMediaControls,
        onStopCommand = ::stopFromMediaControls,
    )

    /** Active Media3 [MediaSession] when parcel or custom radio audio is active, or `null`. */
    val activeMediaSession: MediaSession?
        get() = mediaSessionController.activeSession

    /** Observable state for [app.linkpoint.viewer.ViewerService]'s `MediaStyle` notification. */
    val mediaNotificationState: StateFlow<ParcelMediaNotificationState> =
        mediaSessionController.notificationState

    internal val music = StreamPlayer(
        context = context,
        scope = scope,
        mediaPlayerFactory = resolvedMediaPlayerFactory,
        isPrimaryAudio = true,
        cacheController = cacheController,
        onPlayerChanged = { syncMediaSession() },
        onAudioBecomingNoisy = ::handleAudioBecomingNoisy,
        ioDispatcher = ioDispatcher,
        mainDispatcher = mainDispatcher,
    ) { s, m, meta ->
        _state.value = _state.value.copy(music = s, musicMessage = m, musicMeta = meta)
        syncMediaSession()
    }
    internal val media = StreamPlayer(
        context = context,
        scope = scope,
        mediaPlayerFactory = resolvedMediaPlayerFactory,
        isPrimaryAudio = false,
        cacheController = cacheController,
        onPlayerChanged = { syncMediaSession() },
        onAudioBecomingNoisy = ::handleAudioBecomingNoisy,
        ioDispatcher = ioDispatcher,
        mainDispatcher = mainDispatcher,
    ) { s, m, meta ->
        _state.value = _state.value.copy(mediaStatus = s, mediaMessage = m, mediaMeta = meta)
        syncMediaSession()
    }
    private var lastSeek = Float.NaN
    private var lastMediaUrl: String? = null
    private var lastEffectiveMusicUrl: String? = null
    private var lastMusicConfigured = false
    private var lastMediaConfigured = false
    private var suspendedForCacheReset = false

    init {
        val focusFlow: StateFlow<MediaFocusState> =
            audioFocusCoordinator?.mediaFocusState ?: MutableStateFlow(MediaFocusState.GAINED)
        scope.launch(mainDispatcher) {
            val baseInputs = combine(
                session.state,
                session.parcel,
                session.parcelMedia,
                session.mediaPlayback,
                settings,
            ) { st, parcel, pm, pb, cfg ->
                Inputs(
                    connected = st == ConnectionState.CONNECTED,
                    musicUrl = parcel?.musicUrl?.takeIf { it.isNotBlank() },
                    parcelName = parcel?.name?.takeIf { it.isNotBlank() },
                    media = pm,
                    playback = pb,
                    cfg = cfg,
                )
            }
            val controlInputs = combine(
                mediaOverride,
                customUrl,
                focusFlow,
                userPaused,
                stoppedMusicUrl,
            ) { ov, c, f, paused, stoppedUrl ->
                ControlInputs(ov, c, f, paused, stoppedUrl)
            }
            val meteredInputs = combine(
                dataSaverActive,
                meteredAudioOverride,
            ) { saverActive, meteredOverride ->
                saverActive to meteredOverride
            }
            combine(baseInputs, controlInputs, session.region, meteredInputs) { inp, ctrl, region, metered ->
                ApplySnapshot(
                    inputs = inp,
                    override = ctrl.override,
                    custom = ctrl.custom,
                    focusState = ctrl.focusState,
                    paused = ctrl.paused,
                    stoppedMusicUrl = ctrl.stoppedMusicUrl,
                    regionName = region?.name?.takeIf { it.isNotBlank() },
                    dataSaverActive = metered.first,
                    meteredOverrideActive = metered.second,
                )
            }.collect { snap ->
                apply(
                    i = snap.inputs,
                    override = snap.override,
                    custom = snap.custom,
                    observedFocusState = snap.focusState,
                    paused = snap.paused,
                    stoppedUrl = snap.stoppedMusicUrl,
                    regionName = snap.regionName,
                    saverActive = snap.dataSaverActive,
                    meteredOverride = snap.meteredOverrideActive,
                )
            }
        }
    }

    private class ControlInputs(
        val override: MediaUserOverride,
        val custom: String,
        val focusState: MediaFocusState,
        val paused: Boolean,
        val stoppedMusicUrl: String?,
    )

    private class ApplySnapshot(
        val inputs: Inputs,
        val override: MediaUserOverride,
        val custom: String,
        val focusState: MediaFocusState,
        val paused: Boolean,
        val stoppedMusicUrl: String?,
        val regionName: String?,
        val dataSaverActive: Boolean,
        val meteredOverrideActive: Boolean,
    )

    private class Inputs(
        val connected: Boolean,
        val musicUrl: String?,
        val parcelName: String?,
        val media: ParcelMedia?,
        val playback: app.linkpoint.core.model.MediaPlayback,
        val cfg: AudioSettings,
    )

    /** Set the explicit resident override for parcel audio media playback. */
    fun setMediaOverride(override: MediaUserOverride) {
        if (override != MediaUserOverride.FORCE_STOP) {
            userPaused.value = false
        }
        mediaOverride.value = override
    }

    /** Toggle parcel audio media playback based on current live playback and simulator state. */
    fun toggleMediaPlayback() {
        val next = ParcelMediaOverrideLogic.nextOverrideForToggle(
            currentlyPlaying = _state.value.isMediaPlaying,
            simulatorState = session.mediaPlayback.value.state,
        )
        mediaOverride.value = next
        if (next != MediaUserOverride.FORCE_STOP) {
            userPaused.value = false
            val _ = audioFocusCoordinator?.requestMediaFocusRecovery()
        }
    }

    /** Toggle play/pause from notification or Bluetooth AVRCP media controls. */
    fun togglePlayPause() {
        val st = _state.value
        val activelyPlaying = st.music == StreamStatus.PLAYING ||
            st.music == StreamStatus.PREPARING ||
            st.mediaStatus == StreamStatus.PLAYING ||
            st.mediaStatus == StreamStatus.PREPARING
        if (activelyPlaying && !userPaused.value) {
            pauseFromMediaControls()
        } else {
            playFromMediaControls()
        }
    }

    /** Resume parcel audio from MediaSession / lock-screen controls while respecting mute state. */
    fun playFromMediaControls() {
        if (!ParcelAudioPlaybackControlLogic.canResumeFromMediaControls(settings.value.masterMuted)) {
            return
        }
        userPaused.value = false
        val _ = audioFocusCoordinator?.requestMediaFocusRecovery()
    }

    /** Pause parcel audio from MediaSession / lock-screen controls while keeping session resumable. */
    fun pauseFromMediaControls() {
        if (lastMusicConfigured || lastMediaConfigured) {
            userPaused.value = true
        }
    }

    /** Stop parcel audio from MediaSession / notification Stop action and release MediaSession. */
    fun stopFromMediaControls() {
        userPaused.value = false
        val currentMusicUrl = _state.value.activeMusicUrl
        if (currentMusicUrl != null) {
            stoppedMusicUrl.value = currentMusicUrl
        }
        if (lastMediaConfigured || _state.value.isMediaPlaying) {
            mediaOverride.value = MediaUserOverride.FORCE_STOP
        }
        lastMusicConfigured = false
        lastMediaConfigured = false
        suspendedForCacheReset = false
        mediaSessionController.release()
        music.release()
        media.release()
        val _ = audioFocusCoordinator?.setMediaPlaybackWanted(false)
    }

    /** Release the active Media3 [MediaSession] (e.g. on [app.linkpoint.viewer.ViewerService.onDestroy]). */
    fun releaseMediaSession() {
        mediaSessionController.release()
    }

    /** Set or clear a custom radio/stream URL override (takes precedence over parcel music URL when non-blank). */
    fun setCustomMusicUrl(url: String) {
        val clean = url.trim()
        prefs.customMusicUrl = clean
        userPaused.value = false
        stoppedMusicUrl.value = null
        customUrl.value = clean
        if (clean.isNotBlank()) {
            val _ = audioFocusCoordinator?.requestMediaFocusRecovery()
        }
    }

    /** Allow parcel music and audio media playback on metered networks for the remainder of this session. */
    fun allowPlaybackOnMeteredNetwork() {
        meteredAudioOverride.value = true
        userPaused.value = false
        stoppedMusicUrl.value = null
        val _ = audioFocusCoordinator?.requestMediaFocusRecovery()
    }

    /** Clears the session-scoped metered playback override (e.g. on disconnect or logout). */
    fun resetMeteredAudioOverride() {
        meteredAudioOverride.value = false
    }

    /** Force reconnect the currently active music stream. */
    fun reconnectMusic() {
        userPaused.value = false
        stoppedMusicUrl.value = null
        val _ = audioFocusCoordinator?.requestMediaFocusRecovery()
        music.reconnect()
    }

    fun releaseActivePlayersForCacheReset() {
        suspendedForCacheReset = true
        mediaSessionController.release()
        music.releaseForCacheReset()
        media.releaseForCacheReset()
        val _ = audioFocusCoordinator?.setMediaPlaybackWanted(false)
    }

    fun reconnectActiveStreams() {
        suspendedForCacheReset = false
        if (!music.canReconnect && !media.canReconnect) return
        val focusState = audioFocusCoordinator?.setMediaPlaybackWanted(true) ?: MediaFocusState.GAINED
        if (focusState == MediaFocusState.PAUSED) return
        val volumeScale = if (focusState == MediaFocusState.DUCKED) {
            AppAudioFocusCoordinator.DUCK_VOLUME_MULTIPLIER
        } else {
            1f
        }
        val cfg = settings.value
        music.setVolume(cfg.effectiveMusicVolume * volumeScale)
        media.setVolume(cfg.effectiveMediaVolume * volumeScale)
        music.reconnect()
        media.reconnect()
    }

    private fun handleAudioBecomingNoisy() {
        val coordinator = audioFocusCoordinator
        if (coordinator != null) {
            coordinator.onMediaAudioBecomingNoisy()
        } else {
            userPaused.value = true
        }
    }

    private fun apply(
        i: Inputs,
        override: MediaUserOverride,
        custom: String,
        observedFocusState: MediaFocusState,
        paused: Boolean,
        stoppedUrl: String?,
        regionName: String?,
        saverActive: Boolean,
        meteredOverride: Boolean,
    ) {
        if (suspendedForCacheReset) return
        val meteredBlocked = ParcelAudioPlaybackControlLogic.isMeteredGateBlocking(
            dataSaverActive = saverActive,
            meteredOverrideActive = meteredOverride,
        )
        val effectiveMusicUrl = custom.takeIf { it.isNotBlank() } ?: i.musicUrl
        if (effectiveMusicUrl != lastEffectiveMusicUrl) {
            lastEffectiveMusicUrl = effectiveMusicUrl
            if (paused) userPaused.value = false
            if (stoppedUrl != null && stoppedUrl != effectiveMusicUrl) {
                stoppedMusicUrl.value = null
            }
        }
        val activeStoppedUrl = if (stoppedUrl == effectiveMusicUrl) stoppedUrl else null
        // Allow custom radio stream even when not on a music-enabled parcel; parcel streams require connection.
        val allowMusicHere = if (custom.isNotBlank()) true else i.connected
        val musicWouldPlayUnmetered = ParcelAudioPlaybackControlLogic.shouldPlayMusic(
            allowMusicHere = allowMusicHere,
            effectiveMusicOn = i.cfg.effectiveMusicOn,
            effectiveMusicUrl = effectiveMusicUrl,
            stoppedMusicUrl = activeStoppedUrl,
            meteredBlocked = false,
        )
        val musicConfigured = ParcelAudioPlaybackControlLogic.shouldPlayMusic(
            allowMusicHere = allowMusicHere,
            effectiveMusicOn = i.cfg.effectiveMusicOn,
            effectiveMusicUrl = effectiveMusicUrl,
            stoppedMusicUrl = activeStoppedUrl,
            meteredBlocked = meteredBlocked,
        )

        val audio = i.media?.takeIf { it.isAudioOnly && it.url.isNotBlank() }
        val currentMediaUrl = audio?.url
        val reconciledOverride = ParcelMediaOverrideLogic.reconcileOverride(
            currentOverride = override,
            previousMediaUrl = lastMediaUrl,
            currentMediaUrl = currentMediaUrl,
            simulatorState = i.playback.state,
        )
        lastMediaUrl = currentMediaUrl
        if (reconciledOverride != override) {
            mediaOverride.value = reconciledOverride
        }

        val mediaWouldPlayUnmetered = ParcelMediaOverrideLogic.shouldPlayMedia(
            connected = i.connected,
            mediaOn = i.cfg.effectiveMediaOn,
            hasAudioMedia = audio != null,
            simulatorState = i.playback.state,
            override = reconciledOverride,
            meteredBlocked = false,
        )
        val mediaConfigured = ParcelMediaOverrideLogic.shouldPlayMedia(
            connected = i.connected,
            mediaOn = i.cfg.effectiveMediaOn,
            hasAudioMedia = audio != null,
            simulatorState = i.playback.state,
            override = reconciledOverride,
            meteredBlocked = meteredBlocked,
        )
        val meteredPaused = meteredBlocked && (musicWouldPlayUnmetered || mediaWouldPlayUnmetered)

        val effectivePaused = paused && (musicConfigured || mediaConfigured)
        if (!musicConfigured && !mediaConfigured && paused) {
            userPaused.value = false
        }
        lastMusicConfigured = musicConfigured
        lastMediaConfigured = mediaConfigured

        val musicWanted = musicConfigured && !effectivePaused
        val mediaWanted = mediaConfigured && !effectivePaused

        val focusState = audioFocusCoordinator?.setMediaPlaybackWanted(musicWanted || mediaWanted)
            ?: observedFocusState
        val allowAudioOutput = focusState != MediaFocusState.PAUSED
        val volumeScale = if (focusState == MediaFocusState.DUCKED) {
            AppAudioFocusCoordinator.DUCK_VOLUME_MULTIPLIER
        } else {
            1f
        }

        music.update(
            url = if (musicConfigured) effectiveMusicUrl else null,
            play = musicWanted && allowAudioOutput,
            loop = true,
            volume = i.cfg.effectiveMusicVolume * volumeScale,
        )

        media.update(
            url = if (mediaConfigured) audio?.url else null,
            play = mediaWanted && allowAudioOutput,
            loop = i.playback.loop || (audio?.loop == true),
            volume = i.cfg.effectiveMediaVolume * volumeScale,
        )
        if (!mediaConfigured) {
            lastSeek = Float.NaN
        } else if (audio != null && i.playback.timeSeconds != lastSeek) {
            if (i.playback.timeSeconds > 0f) media.seekTo((i.playback.timeSeconds * 1000).toInt())
            lastSeek = i.playback.timeSeconds
        }
        _state.value = _state.value.copy(
            musicUrl = i.musicUrl,
            customMusicUrl = custom,
            activeMusicUrl = effectiveMusicUrl,
            media = i.media,
            mediaOverride = reconciledOverride,
            mediaWanted = mediaWanted,
            meteredPaused = meteredPaused,
            meteredOverrideActive = meteredOverride,
        )
        syncMediaSession(
            parcelNameOverride = i.parcelName,
            regionNameOverride = regionName,
        )
    }

    private fun syncMediaSession(
        parcelNameOverride: String? = null,
        regionNameOverride: String? = null,
    ) {
        val cfg = settings.value
        val keepSession = ParcelAudioPlaybackControlLogic.shouldKeepSessionActive(
            musicConfigured = lastMusicConfigured,
            mediaConfigured = lastMediaConfigured,
            masterMuted = cfg.masterMuted,
        )
        if (!keepSession) {
            mediaSessionController.release()
            return
        }
        val st = _state.value
        val useMusic = lastMusicConfigured && music.activePlayer != null
        val activePlayer = if (useMusic) music.activePlayer else media.activePlayer
        val activeMeta = if (useMusic) st.musicMeta else st.mediaMeta
        val isPlaying = if (useMusic) {
            st.music == StreamStatus.PLAYING || st.music == StreamStatus.PREPARING
        } else {
            st.mediaStatus == StreamStatus.PLAYING || st.mediaStatus == StreamStatus.PREPARING
        }
        val parcelName = parcelNameOverride ?: session.parcel.value?.name?.takeIf { it.isNotBlank() }
        val regionName = regionNameOverride ?: session.region.value?.name?.takeIf { it.isNotBlank() }
        val fallbackTitle = runCatching {
            app.linkpoint.viewer.LocalizedContextProvider.wrap(appContext)
                .getString(R.string.media_default_title)
        }.getOrDefault("Parcel audio")

        mediaSessionController.sync(
            player = activePlayer,
            active = activePlayer != null,
            meta = activeMeta,
            parcelName = parcelName,
            regionName = regionName,
            fallbackTitle = fallbackTitle,
            isPlaying = isPlaying,
        )
    }

    /**
     * Re-syncs [MediaSession] metadata on the main thread after an in-app or system locale change
     * so fallback strings like [R.string.media_default_title] reflect the active locale.
     */
    fun refreshLocale() {
        scope.launch(mainDispatcher) {
            syncMediaSession()
        }
    }

    fun release() {
        suspendedForCacheReset = false
        mediaSessionController.release()
        music.release()
        media.release()
        val _ = audioFocusCoordinator?.setMediaPlaybackWanted(false)
    }
}
