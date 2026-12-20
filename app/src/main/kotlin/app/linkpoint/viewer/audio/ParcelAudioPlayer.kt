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
import app.linkpoint.viewer.data.StreamBookmark
import app.linkpoint.viewer.data.StreamLibraryCodec
import app.linkpoint.viewer.data.StreamLibrarySnapshot
import app.linkpoint.viewer.data.StreamLibraryStore
import app.linkpoint.viewer.data.StreamingCacheController
import app.linkpoint.viewer.data.TrackJournalEntry
import app.linkpoint.viewer.media.ActiveExoPlayerRegistry
import app.linkpoint.viewer.media.MediaPlayerFactory
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.net.URI
import java.util.UUID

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
    /**
     * True while a parcel/custom audio session remains configured and unmuted so [app.linkpoint.viewer.ViewerService]
     * retains `FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK` across transient background pauses and reconnects.
     */
    val mediaContinuityActive: Boolean = false,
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

/** Preferred audio source selected from Android Auto or media controls without overwriting saved preferences. */
enum class ParcelAudioSourcePreference {
    /** Default precedence: custom stream override if set, otherwise current parcel music. */
    DEFAULT,

    /** Explicitly play the current parcel's music stream when available. */
    PARCEL_MUSIC,

    /** Explicitly play the saved custom radio stream URL when non-blank. */
    CUSTOM_STREAM,
}

/** Snapshot of current parcel/custom audio availability for Android Auto browse tree generation. */
data class ParcelAudioBrowseSnapshot(
    val connected: Boolean,
    val parcelName: String?,
    val regionName: String?,
    val parcelMusicUrl: String?,
    val musicMeta: StreamMeta,
    val parcelMediaUrl: String?,
    val mediaMeta: StreamMeta,
    val customMusicUrl: String,
    val hideLocation: Boolean,
    val masterMuted: Boolean,
    val meteredBlocked: Boolean,
    val isMusicPlaying: Boolean,
    val isMediaPlaying: Boolean,
    val bookmarks: List<StreamBookmark> = emptyList(),
)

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
    private val hideLocation: StateFlow<Boolean> = MutableStateFlow(false),
    private val streamLibraryStore: StreamLibraryStore = StreamLibraryStore(
        StreamLibraryStore.defaultFile(context.applicationContext),
    ),
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val autoReconnectActive: StateFlow<Boolean> = MutableStateFlow(false),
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
    private val libraryLock = Any()
    private val initialLibrary = streamLibraryStore.load()
    private val _trackJournal = MutableStateFlow(initialLibrary.trackJournal)
    val trackJournal: StateFlow<List<TrackJournalEntry>> = _trackJournal
    private val _bookmarks = MutableStateFlow(initialLibrary.bookmarks)
    val bookmarks: StateFlow<List<StreamBookmark>> = _bookmarks
    private val mediaOverride = MutableStateFlow(MediaUserOverride.FOLLOW_SIMULATOR)
    private val customUrl = MutableStateFlow(prefs.customMusicUrl)
    private val userPaused = MutableStateFlow(false)
    private val stoppedMusicUrl = MutableStateFlow<String?>(null)
    private val meteredAudioOverride = MutableStateFlow(false)
    private val sourcePreference = MutableStateFlow(ParcelAudioSourcePreference.DEFAULT)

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
        recordTrackFromStream(meta = meta, fallbackStreamUrl = _state.value.activeMusicUrl)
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
        recordTrackFromStream(meta = meta, fallbackStreamUrl = _state.value.media?.url)
        syncMediaSession()
    }
    private var lastSeek = Float.NaN
    private var lastMediaUrl: String? = null
    private var lastEffectiveMusicUrl: String? = null

    @Volatile private var lastMusicConfigured = false

    @Volatile private var lastMediaConfigured = false

    @Volatile private var awaitingPostReconnectParcel = false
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
                    connectionState = st,
                    connected = ParcelAudioPlaybackControlLogic.allowsParcelStreams(st),
                    hasParcelData = parcel != null,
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
            val reconnectContinuityFlow = combine(
                session.reconnectSnapshotActive,
                autoReconnectActive,
            ) { snapshotActive, reconnectActive ->
                snapshotActive || reconnectActive
            }
            val meteredInputs = combine(
                dataSaverActive,
                meteredAudioOverride,
                hideLocation,
                sourcePreference,
                reconnectContinuityFlow,
            ) { saverActive, meteredOverride, locationHidden, preferredSource, reconnectContinuity ->
                PolicyInputs(
                    dataSaverActive = saverActive,
                    meteredOverrideActive = meteredOverride,
                    hideLocation = locationHidden,
                    sourcePreference = preferredSource,
                    reconnectContinuityActive = reconnectContinuity,
                )
            }
            combine(baseInputs, controlInputs, session.region, meteredInputs) { inp, ctrl, region, policy ->
                ApplySnapshot(
                    inputs = inp,
                    override = ctrl.override,
                    custom = ctrl.custom,
                    focusState = ctrl.focusState,
                    paused = ctrl.paused,
                    stoppedMusicUrl = ctrl.stoppedMusicUrl,
                    regionName = region?.name?.takeIf { it.isNotBlank() },
                    dataSaverActive = policy.dataSaverActive,
                    meteredOverrideActive = policy.meteredOverrideActive,
                    hideLocation = policy.hideLocation,
                    sourcePreference = policy.sourcePreference,
                    reconnectContinuityActive = policy.reconnectContinuityActive,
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
                    locationHidden = snap.hideLocation,
                    preferredSource = snap.sourcePreference,
                    reconnectContinuityActive = snap.reconnectContinuityActive,
                )
            }
        }
    }

    private class PolicyInputs(
        val dataSaverActive: Boolean,
        val meteredOverrideActive: Boolean,
        val hideLocation: Boolean,
        val sourcePreference: ParcelAudioSourcePreference,
        val reconnectContinuityActive: Boolean,
    )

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
        val hideLocation: Boolean,
        val sourcePreference: ParcelAudioSourcePreference,
        val reconnectContinuityActive: Boolean,
    )

    private class Inputs(
        val connectionState: ConnectionState,
        val connected: Boolean,
        val hasParcelData: Boolean,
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

    /** Resume parcel audio from MediaSession / lock-screen controls while respecting mute and metered gates. */
    fun playFromMediaControls() {
        if (!canStartFromCarOrMediaControls()) {
            return
        }
        userPaused.value = false
        val _ = audioFocusCoordinator?.requestMediaFocusRecovery()
    }

    /** Start or resume the current parcel's music stream from Android Auto / Media3 browse selection. */
    fun playParcelMusicFromMediaControls(): Boolean {
        if (!canStartFromCarOrMediaControls()) return false
        val parcelUrl = session.parcel.value?.musicUrl?.takeIf { it.isNotBlank() } ?: return false
        if (session.state.value != ConnectionState.CONNECTED) return false
        sourcePreference.value = ParcelAudioSourcePreference.PARCEL_MUSIC
        stoppedMusicUrl.value = null
        userPaused.value = false
        val _ = audioFocusCoordinator?.requestMediaFocusRecovery()
        val _ = parcelUrl
        return true
    }

    /** Start or resume the current parcel's audio-only media stream from Android Auto / Media3 browse selection. */
    fun playParcelMediaFromMediaControls(): Boolean {
        if (!canStartFromCarOrMediaControls()) return false
        val audioMedia = session.parcelMedia.value?.takeIf { it.isAudioOnly && it.url.isNotBlank() } ?: return false
        if (session.state.value != ConnectionState.CONNECTED) return false
        mediaOverride.value = MediaUserOverride.FORCE_PLAY
        userPaused.value = false
        val _ = audioFocusCoordinator?.requestMediaFocusRecovery()
        val _ = audioMedia
        return true
    }

    /** Start or resume the saved custom radio stream URL from Android Auto / Media3 browse selection (works offline). */
    fun playCustomStreamFromMediaControls(): Boolean {
        if (!canStartFromCarOrMediaControls()) return false
        val savedCustom = customUrl.value.trim().ifBlank { prefs.customMusicUrl.trim() }
        if (savedCustom.isEmpty()) return false
        if (customUrl.value != savedCustom) {
            customUrl.value = savedCustom
        }
        sourcePreference.value = ParcelAudioSourcePreference.CUSTOM_STREAM
        stoppedMusicUrl.value = null
        userPaused.value = false
        val _ = audioFocusCoordinator?.requestMediaFocusRecovery()
        return true
    }

    private fun canStartFromCarOrMediaControls(): Boolean {
        if (!ParcelAudioPlaybackControlLogic.canResumeFromMediaControls(settings.value.masterMuted)) {
            return false
        }
        if (ParcelAudioPlaybackControlLogic.isMeteredGateBlocking(
                dataSaverActive = dataSaverActive.value,
                meteredOverrideActive = meteredAudioOverride.value,
            )
        ) {
            return false
        }
        return true
    }

    /** Releases any standalone session before [ParcelAudioMediaLibraryService] creates the authoritative session. */
    internal fun prepareForLibrarySession() {
        mediaSessionController.releaseStandaloneSession()
    }

    /** Attaches the authoritative `MediaLibrarySession` owned by [ParcelAudioMediaLibraryService]. */
    internal fun attachLibrarySession(
        librarySession: MediaSession,
        onStateSync: (active: Boolean, isPlaying: Boolean, metadata: androidx.media3.common.MediaMetadata?) -> Unit,
    ) {
        mediaSessionController.attachExternalSession(librarySession, onStateSync)
        syncMediaSession()
    }

    /** Detaches the `MediaLibrarySession` when [ParcelAudioMediaLibraryService] is destroyed and restores standalone sync if active. */
    internal fun detachLibrarySession(librarySession: MediaSession) {
        mediaSessionController.detachExternalSession(librarySession)
        syncMediaSession()
    }

    /** Returns an immutable snapshot of parcel/custom audio state for the Android Auto Media3 browse tree. */
    fun browseStateSnapshot(): ParcelAudioBrowseSnapshot {
        val st = _state.value
        val connected = session.state.value == ConnectionState.CONNECTED
        val parcel = session.parcel.value
        val audioMedia = session.parcelMedia.value?.takeIf { it.isAudioOnly && it.url.isNotBlank() }
        val locationHidden = hideLocation.value
        return ParcelAudioBrowseSnapshot(
            connected = connected,
            parcelName = if (locationHidden) null else parcel?.name?.takeIf { it.isNotBlank() },
            regionName = if (locationHidden) null else session.region.value?.name?.takeIf { it.isNotBlank() },
            parcelMusicUrl = if (connected) parcel?.musicUrl?.takeIf { it.isNotBlank() } else null,
            musicMeta = st.musicMeta,
            parcelMediaUrl = if (connected) audioMedia?.url else null,
            mediaMeta = st.mediaMeta,
            customMusicUrl = customUrl.value.trim().ifBlank { prefs.customMusicUrl.trim() },
            hideLocation = locationHidden,
            masterMuted = settings.value.masterMuted,
            meteredBlocked = ParcelAudioPlaybackControlLogic.isMeteredGateBlocking(
                dataSaverActive = dataSaverActive.value,
                meteredOverrideActive = meteredAudioOverride.value,
            ),
            isMusicPlaying = st.music == StreamStatus.PLAYING || st.music == StreamStatus.PREPARING,
            isMediaPlaying = st.isMediaPlaying,
            bookmarks = _bookmarks.value,
        )
    }

    /**
     * Records a non-empty [StreamMeta.nowPlaying] title into the bounded persistent track journal,
     * deduplicating consecutive identical titles on the same stream URL and omitting parcel/region
     * names whenever Privacy Shield (`hideLocation`) is active.
     */
    internal fun recordTrackFromStream(
        meta: StreamMeta,
        fallbackStreamUrl: String?,
    ) {
        val rawTitle = meta.nowPlaying?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val streamUrl = meta.resolvedUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackStreamUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: ""
        val locationHidden = hideLocation.value
        val parcelName = if (locationHidden) null else session.parcel.value?.name?.takeIf { it.isNotBlank() }
        val regionName = if (locationHidden) null else session.region.value?.name?.takeIf { it.isNotBlank() }
        val now = clockMs()
        val snapshotToSave = synchronized(libraryLock) {
            val current = _trackJournal.value
            val next = StreamLibraryCodec.appendTrack(
                journal = current,
                title = rawTitle,
                station = meta.station,
                streamUrl = streamUrl,
                recordedAtMs = now,
                parcelName = parcelName,
                regionName = regionName,
            )
            if (next === current || next == current) return@synchronized null
            _trackJournal.value = next
            StreamLibrarySnapshot(trackJournal = next, bookmarks = _bookmarks.value)
        }
        if (snapshotToSave != null) {
            persistLibrarySnapshot(snapshotToSave)
        }
    }

    /** Clears all entries from the local track journal. */
    fun clearTrackJournal() {
        val snapshotToSave = synchronized(libraryLock) {
            if (_trackJournal.value.isEmpty()) return@synchronized null
            _trackJournal.value = emptyList()
            StreamLibrarySnapshot(trackJournal = emptyList(), bookmarks = _bookmarks.value)
        }
        if (snapshotToSave != null) {
            persistLibrarySnapshot(snapshotToSave)
        }
    }

    /** Removes a single entry from the local track journal by [entryId]. */
    fun removeTrackJournalEntry(entryId: String): Boolean {
        val snapshotToSave = synchronized(libraryLock) {
            val current = _trackJournal.value
            val next = current.filterNot { it.id == entryId }
            if (next.size == current.size) return@synchronized null
            _trackJournal.value = next
            StreamLibrarySnapshot(trackJournal = next, bookmarks = _bookmarks.value)
        } ?: return false
        persistLibrarySnapshot(snapshotToSave)
        return true
    }

    /**
     * Validates [url] against [app.linkpoint.core.audio.StreamUrlResolver.isPlayableHttpUrl] and
     * [app.linkpoint.viewer.net.ParcelMediaHttpGuard] and adds (or updates by URL) a persistent
     * stream bookmark. Returns `null` if [url] is invalid or non-public.
     */
    fun addBookmark(label: String, url: String): StreamBookmark? {
        val cleanUrl = url.trim()
        if (!StreamLibraryCodec.isAllowedBookmarkUrl(cleanUrl)) return null
        val fallbackLabel = runCatching { URI(cleanUrl).host?.takeIf { it.isNotBlank() } }.getOrNull() ?: cleanUrl
        val cleanLabel = label.trim().ifEmpty { fallbackLabel }
        val now = clockMs()
        val (savedBookmark, snapshotToSave) = synchronized(libraryLock) {
            val current = _bookmarks.value
            val existing = current.firstOrNull { it.url.equals(cleanUrl, ignoreCase = false) }
            if (existing != null) {
                val updatedBookmark = existing.copy(label = cleanLabel)
                val next = current.map { if (it.id == existing.id) updatedBookmark else it }
                _bookmarks.value = next
                updatedBookmark to StreamLibrarySnapshot(trackJournal = _trackJournal.value, bookmarks = next)
            } else {
                val created = StreamBookmark(
                    id = UUID.randomUUID().toString(),
                    label = cleanLabel,
                    url = cleanUrl,
                    createdAtMs = now,
                )
                val next = (listOf(created) + current).take(StreamLibraryCodec.MAX_BOOKMARKS)
                _bookmarks.value = next
                created to StreamLibrarySnapshot(trackJournal = _trackJournal.value, bookmarks = next)
            }
        }
        persistLibrarySnapshot(snapshotToSave)
        return savedBookmark
    }

    /** Renames an existing stream bookmark; returns `false` if [newLabel] is blank or [bookmarkId] is unknown. */
    fun renameBookmark(bookmarkId: String, newLabel: String): Boolean {
        val cleanLabel = newLabel.trim()
        if (cleanLabel.isEmpty()) return false
        val snapshotToSave = synchronized(libraryLock) {
            val current = _bookmarks.value
            if (current.none { it.id == bookmarkId }) return@synchronized null
            val next = current.map { if (it.id == bookmarkId) it.copy(label = cleanLabel) else it }
            _bookmarks.value = next
            StreamLibrarySnapshot(trackJournal = _trackJournal.value, bookmarks = next)
        } ?: return false
        persistLibrarySnapshot(snapshotToSave)
        return true
    }

    /** Deletes a saved stream bookmark by [bookmarkId]. */
    fun removeBookmark(bookmarkId: String): Boolean {
        val snapshotToSave = synchronized(libraryLock) {
            val current = _bookmarks.value
            val next = current.filterNot { it.id == bookmarkId }
            if (next.size == current.size) return@synchronized null
            _bookmarks.value = next
            StreamLibrarySnapshot(trackJournal = _trackJournal.value, bookmarks = next)
        } ?: return false
        persistLibrarySnapshot(snapshotToSave)
        return true
    }

    /**
     * Plays a saved stream bookmark while enforcing [ParcelAudioPlaybackControlLogic] master mute
     * and metered Data Saver gates, URL security validation, and keeping [Prefs.customMusicUrl]
     * synchronized as the active override for backward compatibility. Works offline.
     */
    fun playBookmark(bookmarkId: String): Boolean {
        if (!canStartFromCarOrMediaControls()) return false
        val bookmark = _bookmarks.value.firstOrNull { it.id == bookmarkId } ?: return false
        if (!StreamLibraryCodec.isAllowedBookmarkUrl(bookmark.url)) return false
        val now = clockMs()
        val snapshotToSave = synchronized(libraryLock) {
            val next = _bookmarks.value.map {
                if (it.id == bookmarkId) it.copy(lastPlayedAtMs = now) else it
            }
            _bookmarks.value = next
            StreamLibrarySnapshot(trackJournal = _trackJournal.value, bookmarks = next)
        }
        persistLibrarySnapshot(snapshotToSave)
        prefs.customMusicUrl = bookmark.url
        if (customUrl.value != bookmark.url) {
            customUrl.value = bookmark.url
        }
        sourcePreference.value = ParcelAudioSourcePreference.CUSTOM_STREAM
        stoppedMusicUrl.value = null
        userPaused.value = false
        val _ = audioFocusCoordinator?.requestMediaFocusRecovery()
        return true
    }

    private fun persistLibrarySnapshot(snapshot: StreamLibrarySnapshot) {
        scope.launch(ioDispatcher) {
            val _ = streamLibraryStore.save(snapshot)
        }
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
        awaitingPostReconnectParcel = false
        suspendedForCacheReset = false
        _state.value = _state.value.copy(mediaContinuityActive = false)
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
        sourcePreference.value = ParcelAudioSourcePreference.DEFAULT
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

    /**
     * Drops any latched full auto-reconnect continuity state and immediately recomputes
     * [ParcelAudioState.mediaContinuityActive] for terminal disconnect, abort, exhaustion, or logout.
     */
    fun clearReconnectMediaContinuity() {
        awaitingPostReconnectParcel = false
        val keepSession = ParcelAudioPlaybackControlLogic.shouldKeepSessionActive(
            musicConfigured = lastMusicConfigured,
            mediaConfigured = lastMediaConfigured,
            masterMuted = settings.value.masterMuted,
        )
        if (!keepSession) {
            _state.update { current ->
                if (current.mediaContinuityActive) {
                    current.copy(mediaContinuityActive = false)
                } else {
                    current
                }
            }
        }
    }

    /** Force reconnect the currently active music stream. */
    fun reconnectMusic() {
        userPaused.value = false
        stoppedMusicUrl.value = null
        val _ = audioFocusCoordinator?.requestMediaFocusRecovery()
        music.reconnect()
    }

    @Volatile
    internal var onCacheResetReleaseForTesting: (() -> Unit)? = null

    @Volatile
    internal var onCacheResetReconnectForTesting: (() -> Unit)? = null

    fun releaseActivePlayersForCacheReset() {
        suspendedForCacheReset = true
        mediaSessionController.release()
        music.releaseForCacheReset()
        media.releaseForCacheReset()
        val _ = audioFocusCoordinator?.setMediaPlaybackWanted(false)
        onCacheResetReleaseForTesting?.invoke()
    }

    fun reconnectActiveStreams() {
        suspendedForCacheReset = false
        onCacheResetReconnectForTesting?.invoke()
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
        locationHidden: Boolean,
        preferredSource: ParcelAudioSourcePreference,
        reconnectContinuityActive: Boolean,
    ) {
        if (suspendedForCacheReset) return
        val meteredBlocked = ParcelAudioPlaybackControlLogic.isMeteredGateBlocking(
            dataSaverActive = saverActive,
            meteredOverrideActive = meteredOverride,
        )
        val effectiveMusicUrl = when (preferredSource) {
            ParcelAudioSourcePreference.PARCEL_MUSIC -> i.musicUrl ?: custom.takeIf { it.isNotBlank() }
            ParcelAudioSourcePreference.CUSTOM_STREAM -> custom.takeIf { it.isNotBlank() } ?: i.musicUrl
            ParcelAudioSourcePreference.DEFAULT -> custom.takeIf { it.isNotBlank() } ?: i.musicUrl
        }
        val usingCustomUrl = effectiveMusicUrl != null && effectiveMusicUrl == custom.takeIf { it.isNotBlank() } &&
            (preferredSource != ParcelAudioSourcePreference.PARCEL_MUSIC || i.musicUrl == null)
        if (effectiveMusicUrl != lastEffectiveMusicUrl) {
            lastEffectiveMusicUrl = effectiveMusicUrl
            if (paused) userPaused.value = false
            if (stoppedUrl != null && stoppedUrl != effectiveMusicUrl) {
                stoppedMusicUrl.value = null
            }
        }
        val activeStoppedUrl = if (stoppedUrl == effectiveMusicUrl) stoppedUrl else null
        // Allow custom radio stream even when not on a music-enabled parcel; parcel streams require connection.
        val allowMusicHere = if (usingCustomUrl) true else i.connected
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
        val mediaContinuityActive = ParcelAudioPlaybackControlLogic.shouldRetainMediaContinuity(
            musicConfigured = musicConfigured,
            mediaConfigured = mediaConfigured,
            masterMuted = i.cfg.masterMuted,
            wasContinuityActive = _state.value.mediaContinuityActive,
            reconnectContinuityActive = reconnectContinuityActive,
            awaitingPostReconnectParcel = awaitingPostReconnectParcel,
            connectionState = i.connectionState,
            hasParcelData = i.hasParcelData,
        )
        awaitingPostReconnectParcel = when {
            !mediaContinuityActive -> false
            reconnectContinuityActive -> true
            i.connectionState == ConnectionState.CONNECTED && !i.hasParcelData -> awaitingPostReconnectParcel
            else -> false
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
            mediaContinuityActive = mediaContinuityActive,
        )
        syncMediaSession(
            parcelNameOverride = i.parcelName,
            regionNameOverride = regionName,
            hideLocationOverride = locationHidden,
        )
    }

    private fun syncMediaSession(
        parcelNameOverride: String? = null,
        regionNameOverride: String? = null,
        hideLocationOverride: Boolean? = null,
        localeContext: Context = appContext,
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
        val locationHidden = hideLocationOverride ?: hideLocation.value
        val fallbackTitle = resolveFallbackTitle(localeContext)

        mediaSessionController.sync(
            player = activePlayer,
            active = activePlayer != null,
            meta = activeMeta,
            parcelName = parcelName,
            regionName = regionName,
            fallbackTitle = fallbackTitle,
            isPlaying = isPlaying,
            hideLocation = locationHidden,
        )
    }

    internal fun resolveFallbackTitle(localeContext: Context = appContext): String = runCatching {
        app.linkpoint.viewer.LocalizedContextProvider.wrap(localeContext)
            .getString(R.string.media_default_title)
    }.getOrDefault("Parcel audio")

    /**
     * Re-syncs [MediaSession] metadata on the main thread after an in-app or system locale change
     * so fallback strings like [R.string.media_default_title] reflect the active locale.
     */
    fun refreshLocale(refreshContext: Context = appContext) {
        scope.launch(mainDispatcher) {
            syncMediaSession(localeContext = refreshContext)
        }
    }

    fun release() {
        lastMusicConfigured = false
        lastMediaConfigured = false
        awaitingPostReconnectParcel = false
        suspendedForCacheReset = false
        _state.value = _state.value.copy(mediaContinuityActive = false)
        mediaSessionController.release()
        music.release()
        media.release()
        val _ = audioFocusCoordinator?.setMediaPlaybackWanted(false)
    }
}
