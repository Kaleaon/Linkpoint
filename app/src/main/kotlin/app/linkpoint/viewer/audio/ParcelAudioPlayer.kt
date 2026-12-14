package app.linkpoint.viewer.audio

import android.content.Context
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.MediaState
import app.linkpoint.core.model.ParcelMedia
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.StreamingCacheController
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
    ): Boolean {
        if (!connected || !mediaOn || !hasAudioMedia) return false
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
    scope: CoroutineScope,
    settings: StateFlow<AudioSettings>,
    cacheController: StreamingCacheController? = null,
    private val audioFocusCoordinator: AppAudioFocusCoordinator? = null,
) {
    private val _state = MutableStateFlow(ParcelAudioState(customMusicUrl = prefs.customMusicUrl))
    val state: StateFlow<ParcelAudioState> = _state
    private val mediaOverride = MutableStateFlow(MediaUserOverride.FOLLOW_SIMULATOR)
    private val customUrl = MutableStateFlow(prefs.customMusicUrl)

    private val music = StreamPlayer(context, scope, cacheController) { s, m, meta ->
        _state.value = _state.value.copy(music = s, musicMessage = m, musicMeta = meta)
    }
    private val media = StreamPlayer(context, scope, cacheController) { s, m, meta ->
        _state.value = _state.value.copy(mediaStatus = s, mediaMessage = m, mediaMeta = meta)
    }
    private var lastSeek = Float.NaN
    private var lastMediaUrl: String? = null

    init {
        val focusFlow: StateFlow<MediaFocusState> =
            audioFocusCoordinator?.mediaFocusState ?: MutableStateFlow(MediaFocusState.GAINED)
        scope.launch(Dispatchers.Main) {
            combine(session.state, session.parcel, session.parcelMedia, session.mediaPlayback, settings) { st, parcel, pm, pb, cfg ->
                Inputs(st == ConnectionState.CONNECTED, parcel?.musicUrl?.takeIf { it.isNotBlank() }, pm, pb, cfg)
            }.combine(combine(mediaOverride, customUrl, focusFlow) { ov, c, f -> Triple(ov, c, f) }) { inp, (ov, custom, focus) ->
                ApplySnapshot(inp, ov, custom, focus)
            }.collect { snap ->
                apply(snap.inputs, snap.override, snap.custom, snap.focusState)
            }
        }
    }

    private class ApplySnapshot(
        val inputs: Inputs,
        val override: MediaUserOverride,
        val custom: String,
        val focusState: MediaFocusState,
    )

    private class Inputs(
        val connected: Boolean,
        val musicUrl: String?,
        val media: ParcelMedia?,
        val playback: app.linkpoint.core.model.MediaPlayback,
        val cfg: AudioSettings,
    )

    /** Set the explicit resident override for parcel audio media playback. */
    fun setMediaOverride(override: MediaUserOverride) {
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
            audioFocusCoordinator?.requestMediaFocusRecovery()
        }
    }

    /** Set or clear a custom radio/stream URL override (takes precedence over parcel music URL when non-blank). */
    fun setCustomMusicUrl(url: String) {
        val clean = url.trim()
        prefs.customMusicUrl = clean
        customUrl.value = clean
        if (clean.isNotBlank()) {
            audioFocusCoordinator?.requestMediaFocusRecovery()
        }
    }

    /** Force reconnect the currently active music stream. */
    fun reconnectMusic() {
        audioFocusCoordinator?.requestMediaFocusRecovery()
        music.reconnect()
    }

    fun releaseActivePlayersForCacheReset() {
        music.release()
        media.release()
        audioFocusCoordinator?.setMediaPlaybackWanted(false)
    }

    fun reconnectActiveStreams() {
        music.reconnect()
        media.reconnect()
    }

    private fun apply(
        i: Inputs,
        override: MediaUserOverride,
        custom: String,
        observedFocusState: MediaFocusState,
    ) {
        val effectiveMusicUrl = custom.takeIf { it.isNotBlank() } ?: i.musicUrl
        // Allow custom radio stream even when not on a music-enabled parcel; parcel streams require connection.
        val allowMusicHere = if (custom.isNotBlank()) true else i.connected
        val musicWanted = allowMusicHere && i.cfg.effectiveMusicOn && effectiveMusicUrl != null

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

        val mediaWanted = ParcelMediaOverrideLogic.shouldPlayMedia(
            connected = i.connected,
            mediaOn = i.cfg.effectiveMediaOn,
            hasAudioMedia = audio != null,
            simulatorState = i.playback.state,
            override = reconciledOverride,
        )

        val focusState = audioFocusCoordinator?.setMediaPlaybackWanted(musicWanted || mediaWanted)
            ?: observedFocusState
        val allowAudioOutput = focusState != MediaFocusState.PAUSED
        val volumeScale = if (focusState == MediaFocusState.DUCKED) {
            AppAudioFocusCoordinator.DUCK_VOLUME_MULTIPLIER
        } else {
            1f
        }

        music.update(
            url = if (musicWanted) effectiveMusicUrl else null,
            play = musicWanted && allowAudioOutput,
            loop = true,
            volume = i.cfg.effectiveMusicVolume * volumeScale,
        )

        media.update(
            url = if (mediaWanted) audio?.url else null,
            play = mediaWanted && allowAudioOutput,
            loop = i.playback.loop || (audio?.loop == true),
            volume = i.cfg.effectiveMediaVolume * volumeScale,
        )
        if (!mediaWanted) {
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
        )
    }

    fun release() {
        music.release()
        media.release()
        audioFocusCoordinator?.setMediaPlaybackWanted(false)
    }
}
