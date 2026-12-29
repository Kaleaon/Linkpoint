package app.linkpoint.viewer.audio

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import app.linkpoint.viewer.LinkpointApp
import app.linkpoint.viewer.LocalizedContextProvider
import app.linkpoint.viewer.MainActivity
import app.linkpoint.viewer.R
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.StreamBookmark
import app.linkpoint.viewer.data.StreamLibraryCodec
import app.linkpoint.viewer.data.StreamLibraryStore
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import java.net.URI

/** Localized labels for [ParcelAudioBrowseTree] so pure JVM tests stay deterministic without Context. */
data class ParcelAudioBrowseLabels(
    val rootTitle: String = "Linkpoint Audio",
    val currentParcelTitle: String = "Current Parcel",
    val parcelMusicTitle: String = "Parcel Music",
    val parcelMediaTitle: String = "Parcel Audio Media",
    val customStreamTitle: String = "Custom Stream",
    val customStreamEmptySubtitle: String = "No custom stream set",
    val favoritesTitle: String = "Favorites",
    val favoritesEmptySubtitle: String = "No saved streams",
    val defaultMediaTitle: String = "Parcel audio",
) {
    companion object {
        fun fromContext(context: Context): ParcelAudioBrowseLabels {
            val localized = LocalizedContextProvider.wrap(context)
            return ParcelAudioBrowseLabels(
                rootTitle = localized.getString(R.string.auto_media_root_title),
                currentParcelTitle = localized.getString(R.string.auto_media_current_parcel),
                parcelMusicTitle = localized.getString(R.string.auto_media_parcel_music),
                parcelMediaTitle = localized.getString(R.string.auto_media_parcel_media),
                customStreamTitle = localized.getString(R.string.auto_media_custom_stream),
                customStreamEmptySubtitle = localized.getString(R.string.auto_media_custom_stream_empty),
                favoritesTitle = localized.getString(R.string.auto_media_favorites),
                favoritesEmptySubtitle = localized.getString(R.string.auto_media_favorites_empty),
                defaultMediaTitle = localized.getString(R.string.media_default_title),
            )
        }
    }
}

/**
 * Pure-Kotlin Media3 browse tree for Android Auto.
 *
 * Strictly capped at two browsable levels below root (`ROOT` -> `CURRENT_PARCEL` / `CUSTOM_STREAM`
 * / `FAVORITES` -> playable leaf items) to meet Android Auto driver-distraction guidelines, and
 * omits parcel and region names whenever [ParcelAudioBrowseSnapshot.hideLocation] is true.
 */
object ParcelAudioBrowseTree {
    const val MEDIA_ID_ROOT = "linkpoint_auto_root"
    const val MEDIA_ID_CURRENT_PARCEL = "linkpoint_auto_current_parcel"
    const val MEDIA_ID_CUSTOM_STREAM = "linkpoint_auto_custom_stream"
    const val MEDIA_ID_FAVORITES = "linkpoint_auto_favorites"
    const val MEDIA_ID_PARCEL_MUSIC = "linkpoint_auto_parcel_music"
    const val MEDIA_ID_PARCEL_MEDIA = "linkpoint_auto_parcel_media"
    const val MEDIA_ID_CUSTOM_RADIO = "linkpoint_auto_custom_radio"
    const val MEDIA_ID_BOOKMARK_PREFIX = "linkpoint_auto_bookmark:"

    fun bookmarkMediaId(bookmarkId: String): String = "$MEDIA_ID_BOOKMARK_PREFIX$bookmarkId"

    fun parseBookmarkId(mediaId: String?): String? {
        if (mediaId == null || !mediaId.startsWith(MEDIA_ID_BOOKMARK_PREFIX)) return null
        return mediaId.removePrefix(MEDIA_ID_BOOKMARK_PREFIX).takeIf { it.isNotBlank() }
    }

    fun rootItem(labels: ParcelAudioBrowseLabels = ParcelAudioBrowseLabels()): MediaItem = MediaItem.Builder()
        .setMediaId(MEDIA_ID_ROOT)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(labels.rootTitle)
                .setDisplayTitle(labels.rootTitle)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                .build(),
        )
        .build()

    fun childrenOf(
        parentId: String,
        snapshot: ParcelAudioBrowseSnapshot,
        labels: ParcelAudioBrowseLabels = ParcelAudioBrowseLabels(),
    ): List<MediaItem> = when (parentId) {
        MEDIA_ID_ROOT -> listOf(
            currentParcelFolder(snapshot, labels),
            customStreamFolder(snapshot, labels),
            favoritesFolder(snapshot, labels),
        )

        MEDIA_ID_CURRENT_PARCEL -> buildList {
            parcelMusicItem(snapshot, labels)?.let { add(it) }
            parcelMediaItem(snapshot, labels)?.let { add(it) }
        }

        MEDIA_ID_CUSTOM_STREAM -> buildList {
            customRadioItem(snapshot, labels)?.let { add(it) }
        }

        MEDIA_ID_FAVORITES -> snapshot.bookmarks.mapNotNull { bookmarkItem(it) }

        else -> emptyList()
    }

    fun itemFor(
        mediaId: String,
        snapshot: ParcelAudioBrowseSnapshot,
        labels: ParcelAudioBrowseLabels = ParcelAudioBrowseLabels(),
    ): MediaItem? = when (mediaId) {
        MEDIA_ID_ROOT -> rootItem(labels)

        MEDIA_ID_CURRENT_PARCEL -> currentParcelFolder(snapshot, labels)

        MEDIA_ID_CUSTOM_STREAM -> customStreamFolder(snapshot, labels)

        MEDIA_ID_FAVORITES -> favoritesFolder(snapshot, labels)

        MEDIA_ID_PARCEL_MUSIC -> parcelMusicItem(snapshot, labels)

        MEDIA_ID_PARCEL_MEDIA -> parcelMediaItem(snapshot, labels)

        MEDIA_ID_CUSTOM_RADIO -> customRadioItem(snapshot, labels)

        else -> {
            val bookmarkId = parseBookmarkId(mediaId)
            bookmarkId?.let { id ->
                snapshot.bookmarks.firstOrNull { it.id == id }?.let { bookmarkItem(it) }
            }
        }
    }

    /**
     * Voice/text search over the playable leaves (parcel music, parcel media, custom
     * stream, and saved favorites), backing `MEDIA_PLAY_FROM_SEARCH` / Media3 `onSearch`.
     * A blank query returns every playable leaf; otherwise title/subtitle/media-id must contain
     * the query (case-insensitive). Browsable folders are never returned.
     */
    fun searchItems(
        query: String,
        snapshot: ParcelAudioBrowseSnapshot,
        labels: ParcelAudioBrowseLabels = ParcelAudioBrowseLabels(),
    ): List<MediaItem> {
        val leaves = buildList {
            parcelMusicItem(snapshot, labels)?.let { add(it) }
            parcelMediaItem(snapshot, labels)?.let { add(it) }
            customRadioItem(snapshot, labels)?.let { add(it) }
            snapshot.bookmarks.mapNotNull { bookmarkItem(it) }.forEach { add(it) }
        }
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return leaves
        return leaves.filter { item ->
            val metadata = item.mediaMetadata
            listOfNotNull(metadata.title, metadata.subtitle, metadata.displayTitle)
                .any { it.toString().lowercase().contains(needle) } ||
                item.mediaId.lowercase().contains(needle)
        }
    }

    /** Resolves incoming `onAddMediaItems` requests against the current browse tree. */
    fun resolveMediaItems(
        requestedItems: List<MediaItem>,
        snapshot: ParcelAudioBrowseSnapshot,
        labels: ParcelAudioBrowseLabels = ParcelAudioBrowseLabels(),
    ): List<MediaItem> = requestedItems.mapNotNull { requested ->
        val resolved = itemFor(requested.mediaId, snapshot, labels)
        if (resolved != null && resolved.mediaMetadata.isPlayable == true) {
            resolved
        } else {
            null
        }
    }

    private fun currentParcelFolder(
        snapshot: ParcelAudioBrowseSnapshot,
        labels: ParcelAudioBrowseLabels,
    ): MediaItem {
        val locationSubtitle = if (snapshot.hideLocation) {
            null
        } else {
            ParcelAudioMediaMetadataMapper.formatLocationSubtitle(
                parcelName = snapshot.parcelName,
                regionName = snapshot.regionName,
            )
        }
        return MediaItem.Builder()
            .setMediaId(MEDIA_ID_CURRENT_PARCEL)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(labels.currentParcelTitle)
                    .setDisplayTitle(labels.currentParcelTitle)
                    .setSubtitle(locationSubtitle)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS)
                    .build(),
            )
            .build()
    }

    private fun customStreamFolder(
        snapshot: ParcelAudioBrowseSnapshot,
        labels: ParcelAudioBrowseLabels,
    ): MediaItem {
        val subtitle = if (snapshot.customMusicUrl.isNotBlank()) {
            snapshot.musicMeta.station?.takeIf { it.isNotBlank() }
                ?: formatHostLabel(snapshot.customMusicUrl)
        } else {
            labels.customStreamEmptySubtitle
        }
        return MediaItem.Builder()
            .setMediaId(MEDIA_ID_CUSTOM_STREAM)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(labels.customStreamTitle)
                    .setDisplayTitle(labels.customStreamTitle)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS)
                    .build(),
            )
            .build()
    }

    private fun parcelMusicItem(
        snapshot: ParcelAudioBrowseSnapshot,
        labels: ParcelAudioBrowseLabels,
    ): MediaItem? {
        val url = snapshot.parcelMusicUrl?.takeIf { it.isNotBlank() } ?: return null
        val display = ParcelAudioMediaMetadataMapper.toDisplayMetadata(
            meta = snapshot.musicMeta,
            parcelName = snapshot.parcelName,
            regionName = snapshot.regionName,
            fallbackTitle = labels.parcelMusicTitle,
            hideLocation = snapshot.hideLocation,
        )
        return MediaItem.Builder()
            .setMediaId(MEDIA_ID_PARCEL_MUSIC)
            .setUri(url)
            .setMediaMetadata(
                display.toMediaMetadata().buildUpon()
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                    .build(),
            )
            .build()
    }

    private fun parcelMediaItem(
        snapshot: ParcelAudioBrowseSnapshot,
        labels: ParcelAudioBrowseLabels,
    ): MediaItem? {
        val url = snapshot.parcelMediaUrl?.takeIf { it.isNotBlank() } ?: return null
        val display = ParcelAudioMediaMetadataMapper.toDisplayMetadata(
            meta = snapshot.mediaMeta,
            parcelName = snapshot.parcelName,
            regionName = snapshot.regionName,
            fallbackTitle = labels.parcelMediaTitle,
            hideLocation = snapshot.hideLocation,
        )
        return MediaItem.Builder()
            .setMediaId(MEDIA_ID_PARCEL_MEDIA)
            .setUri(url)
            .setMediaMetadata(
                display.toMediaMetadata().buildUpon()
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                    .build(),
            )
            .build()
    }

    private fun customRadioItem(
        snapshot: ParcelAudioBrowseSnapshot,
        labels: ParcelAudioBrowseLabels,
    ): MediaItem? {
        val url = snapshot.customMusicUrl.trim().takeIf { it.isNotEmpty() } ?: return null
        val display = ParcelAudioMediaMetadataMapper.toDisplayMetadata(
            meta = snapshot.musicMeta,
            parcelName = null,
            regionName = null,
            fallbackTitle = labels.customStreamTitle,
            hideLocation = true,
        )
        val subtitle = display.subtitle ?: formatHostLabel(url)
        return MediaItem.Builder()
            .setMediaId(MEDIA_ID_CUSTOM_RADIO)
            .setUri(url)
            .setMediaMetadata(
                display.toMediaMetadata().buildUpon()
                    .setSubtitle(subtitle)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                    .build(),
            )
            .build()
    }

    private fun favoritesFolder(
        snapshot: ParcelAudioBrowseSnapshot,
        labels: ParcelAudioBrowseLabels,
    ): MediaItem {
        val validBookmarks = snapshot.bookmarks.filter { StreamLibraryCodec.isAllowedBookmarkUrl(it.url) }
        val subtitle = validBookmarks.firstOrNull()?.label ?: labels.favoritesEmptySubtitle
        return MediaItem.Builder()
            .setMediaId(MEDIA_ID_FAVORITES)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(labels.favoritesTitle)
                    .setDisplayTitle(labels.favoritesTitle)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_RADIO_STATIONS)
                    .build(),
            )
            .build()
    }

    private fun bookmarkItem(bookmark: StreamBookmark): MediaItem? {
        val url = bookmark.url.trim()
        if (!StreamLibraryCodec.isAllowedBookmarkUrl(url)) return null
        val label = bookmark.label.trim().ifEmpty { formatHostLabel(url) }
        val subtitle = formatHostLabel(url)
        return MediaItem.Builder()
            .setMediaId(bookmarkMediaId(bookmark.id))
            .setUri(url)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(label)
                    .setDisplayTitle(label)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_RADIO_STATION)
                    .build(),
            )
            .build()
    }

    internal fun formatHostLabel(rawUrl: String): String {
        val parsedHost = runCatching { URI(rawUrl.trim()).host?.takeIf { it.isNotBlank() } }.getOrNull()
        return parsedHost ?: rawUrl.trim()
    }
}

/**
 * Pure-Kotlin command router for Android Auto media selection and transport controls, enforcing
 * [ParcelAudioPlaybackControlLogic] metered Data Saver and master mute gates.
 */
internal class ParcelAudioAutoCommandRouter(
    private val isMasterMuted: () -> Boolean,
    private val isMeteredBlocked: () -> Boolean,
    private val onPlayDefault: () -> Unit,
    private val onPlayParcelMusic: () -> Boolean,
    private val onPlayParcelMedia: () -> Boolean,
    private val onPlayCustomStream: () -> Boolean,
    private val onPlayBookmark: (String) -> Boolean = { false },
    private val onPause: () -> Unit,
    private val onStop: () -> Unit,
) {
    fun canStartPlayback(): Boolean {
        if (!ParcelAudioPlaybackControlLogic.canResumeFromMediaControls(isMasterMuted())) return false
        if (isMeteredBlocked()) return false
        return true
    }

    fun selectAndPlay(mediaId: String?): Boolean {
        if (!canStartPlayback()) return false
        ParcelAudioBrowseTree.parseBookmarkId(mediaId)?.let { bookmarkId ->
            return onPlayBookmark(bookmarkId)
        }
        return when (mediaId) {
            ParcelAudioBrowseTree.MEDIA_ID_PARCEL_MUSIC -> onPlayParcelMusic()

            ParcelAudioBrowseTree.MEDIA_ID_PARCEL_MEDIA -> onPlayParcelMedia()

            ParcelAudioBrowseTree.MEDIA_ID_CUSTOM_RADIO -> onPlayCustomStream()

            else -> {
                onPlayDefault()
                true
            }
        }
    }

    fun play(): Boolean {
        if (!canStartPlayback()) return false
        onPlayDefault()
        return true
    }

    fun pause() {
        onPause()
    }

    fun stop() {
        onStop()
    }
}

/**
 * Lightweight Media3 [SimpleBasePlayer] backing [ParcelAudioMediaLibraryService]'s single
 * authoritative `MediaLibrarySession`. Routes Android Auto, Bluetooth AVRCP, and notification
 * transport commands to [ParcelAudioPlayer] without spawning a duplicate `ExoPlayer` when idle.
 */
@OptIn(UnstableApi::class)
internal class ParcelAudioBridgePlayer(
    looper: Looper,
    private val router: ParcelAudioAutoCommandRouter,
) : SimpleBasePlayer(looper) {

    @Volatile
    private var active: Boolean = false

    @Volatile
    private var playing: Boolean = false

    @Volatile
    private var currentMediaId: String = ParcelAudioBrowseTree.MEDIA_ID_PARCEL_MUSIC

    @Volatile
    private var currentMetadata: MediaMetadata = MediaMetadata.EMPTY

    private val mainHandler = Handler(looper)

    fun updatePlaybackState(
        isActive: Boolean,
        isPlaying: Boolean,
        metadata: MediaMetadata?,
        mediaId: String? = null,
    ) {
        active = isActive
        playing = isActive && isPlaying
        if (metadata != null) {
            currentMetadata = metadata
        } else if (!isActive) {
            currentMetadata = MediaMetadata.EMPTY
        }
        if (!mediaId.isNullOrBlank()) {
            currentMediaId = mediaId
        }
        if (Looper.myLooper() == applicationLooper) {
            invalidateState()
        } else {
            val _ = mainHandler.post { invalidateState() }
        }
    }

    override fun getState(): State {
        val commands = Player.Commands.Builder()
            .addAll(
                Player.COMMAND_PLAY_PAUSE,
                Player.COMMAND_STOP,
                Player.COMMAND_PREPARE,
                Player.COMMAND_SET_MEDIA_ITEM,
                Player.COMMAND_CHANGE_MEDIA_ITEMS,
                Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_METADATA,
                Player.COMMAND_GET_TIMELINE,
            )
            .build()
        val playbackState = when {
            playing -> Player.STATE_READY
            active -> Player.STATE_READY
            else -> Player.STATE_IDLE
        }
        val builder = State.Builder()
            .setAvailableCommands(commands)
            .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(playbackState)
            .setPlaylistMetadata(currentMetadata)
        if (active) {
            val item = MediaItem.Builder()
                .setMediaId(currentMediaId)
                .setMediaMetadata(currentMetadata)
                .build()
            val itemData = MediaItemData.Builder(currentMediaId)
                .setMediaItem(item)
                .setMediaMetadata(currentMetadata)
                .setIsDynamic(true)
                .build()
            val _ = builder.setPlaylist(listOf(itemData))
        }
        return builder.build()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (playWhenReady) {
            val _ = router.play()
        } else {
            router.pause()
        }
        return Futures.immediateVoidFuture()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        val _ = router.play()
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        router.stop()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetMediaItems(
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        val targetItem = mediaItems.getOrNull(startIndex.coerceAtLeast(0)) ?: mediaItems.firstOrNull()
        if (targetItem != null) {
            currentMediaId = targetItem.mediaId
            currentMetadata = targetItem.mediaMetadata
            val _ = router.selectAndPlay(targetItem.mediaId)
        }
        return Futures.immediateVoidFuture()
    }
}

/**
 * Exported Media3 [MediaLibraryService] exposing Linkpoint's parcel audio and custom radio stream
 * to Android Auto, Bluetooth AVRCP, and [app.linkpoint.viewer.ViewerService] through one
 * authoritative [MediaLibrarySession] (`linkpoint_parcel_audio`).
 */
@OptIn(UnstableApi::class)
class ParcelAudioMediaLibraryService : MediaLibraryService() {
    private var librarySession: MediaLibrarySession? = null
    private var bridgePlayer: ParcelAudioBridgePlayer? = null
    private var attachedParcelAudio: ParcelAudioPlayer? = null

    override fun onCreate() {
        super.onCreate()
        val appContext = applicationContext
        val router = ParcelAudioAutoCommandRouter(
            isMasterMuted = {
                val host = (appContext as? LinkpointApp)?.hostOrNull
                host?.audioSettings?.value?.masterMuted ?: false
            },
            isMeteredBlocked = {
                val host = (appContext as? LinkpointApp)?.hostOrNull
                host?.parcelAudio?.browseStateSnapshot()?.meteredBlocked ?: false
            },
            onPlayDefault = {
                ensureParcelAudioAttached()?.playFromMediaControls()
            },
            onPlayParcelMusic = {
                ensureParcelAudioAttached()?.playParcelMusicFromMediaControls() ?: false
            },
            onPlayParcelMedia = {
                ensureParcelAudioAttached()?.playParcelMediaFromMediaControls() ?: false
            },
            onPlayCustomStream = {
                ensureParcelAudioAttached()?.playCustomStreamFromMediaControls() ?: false
            },
            onPlayBookmark = { bookmarkId ->
                ensureParcelAudioAttached()?.playBookmark(bookmarkId) ?: false
            },
            onPause = {
                (appContext as? LinkpointApp)?.hostOrNull?.parcelAudio?.pauseFromMediaControls()
            },
            onStop = {
                (appContext as? LinkpointApp)?.hostOrNull?.parcelAudio?.stopFromMediaControls()
            },
        )
        val player = ParcelAudioBridgePlayer(Looper.getMainLooper(), router)
        bridgePlayer = player

        // Release any standalone MediaSession before creating the authoritative MediaLibrarySession
        // with the same SESSION_ID ("linkpoint_parcel_audio").
        val existingParcelAudio = (appContext as? LinkpointApp)?.hostOrNull?.parcelAudio
        existingParcelAudio?.prepareForLibrarySession()

        val openIntent = Intent(appContext, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val sessionActivity = PendingIntent.getActivity(
            appContext,
            REQ_SESSION_ACTIVITY,
            openIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val session = MediaLibrarySession.Builder(this, player, LibraryCallback())
            .setId(ParcelAudioMediaSessionController.SESSION_ID)
            .setSessionActivity(sessionActivity)
            .build()
        librarySession = session

        if (existingParcelAudio != null) {
            attachToParcelAudio(existingParcelAudio, session, player)
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = librarySession

    override fun onDestroy() {
        val session = librarySession
        librarySession = null
        val parcelAudio = attachedParcelAudio
        attachedParcelAudio = null
        if (session != null) {
            parcelAudio?.detachLibrarySession(session)
            session.release()
        }
        bridgePlayer = null
        super.onDestroy()
    }

    private fun ensureParcelAudioAttached(): ParcelAudioPlayer? {
        val already = attachedParcelAudio
        if (already != null) return already
        val app = applicationContext as? LinkpointApp ?: return null
        val parcelAudio = app.host.parcelAudio
        val session = librarySession
        val player = bridgePlayer
        if (session != null && player != null) {
            attachToParcelAudio(parcelAudio, session, player)
        }
        return parcelAudio
    }

    private fun attachToParcelAudio(
        parcelAudio: ParcelAudioPlayer,
        session: MediaLibrarySession,
        player: ParcelAudioBridgePlayer,
    ) {
        if (attachedParcelAudio === parcelAudio) return
        attachedParcelAudio = parcelAudio
        parcelAudio.attachLibrarySession(session) { isActive, isPlaying, metadata ->
            player.updatePlaybackState(
                isActive = isActive,
                isPlaying = isPlaying,
                metadata = metadata,
            )
        }
    }

    private fun currentBrowseSnapshot(): ParcelAudioBrowseSnapshot {
        val appContext = applicationContext
        val host = (appContext as? LinkpointApp)?.hostOrNull
        if (host != null) {
            val session = librarySession
            val player = bridgePlayer
            if (attachedParcelAudio == null && session != null && player != null) {
                attachToParcelAudio(host.parcelAudio, session, player)
            }
            return host.parcelAudio.browseStateSnapshot()
        }
        val prefs = Prefs(appContext)
        val offlineBookmarks = StreamLibraryStore(StreamLibraryStore.defaultFile(appContext)).load().bookmarks
        return ParcelAudioBrowseSnapshot(
            connected = false,
            parcelName = null,
            regionName = null,
            parcelMusicUrl = null,
            musicMeta = StreamMeta(),
            parcelMediaUrl = null,
            mediaMeta = StreamMeta(),
            customMusicUrl = prefs.customMusicUrl.trim(),
            hideLocation = prefs.privacyShieldManualEnabled,
            masterMuted = false,
            meteredBlocked = false,
            isMusicPlaying = false,
            isMediaPlaying = false,
            bookmarks = offlineBookmarks,
        )
    }

    private inner class LibraryCallback : MediaLibrarySession.Callback {
        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val labels = ParcelAudioBrowseLabels.fromContext(applicationContext)
            return Futures.immediateFuture(
                LibraryResult.ofItem(ParcelAudioBrowseTree.rootItem(labels), params),
            )
        }

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val labels = ParcelAudioBrowseLabels.fromContext(applicationContext)
            val children = ParcelAudioBrowseTree.childrenOf(
                parentId = parentId,
                snapshot = currentBrowseSnapshot(),
                labels = labels,
            )
            return Futures.immediateFuture(
                LibraryResult.ofItemList(ImmutableList.copyOf(children), params),
            )
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val labels = ParcelAudioBrowseLabels.fromContext(applicationContext)
            val item = ParcelAudioBrowseTree.itemFor(
                mediaId = mediaId,
                snapshot = currentBrowseSnapshot(),
                labels = labels,
            )
            return if (item != null) {
                Futures.immediateFuture(LibraryResult.ofItem(item, null))
            } else {
                Futures.immediateFuture(LibraryResult.ofError(SessionError.ERROR_BAD_VALUE))
            }
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            // Results are computed synchronously in onGetSearchResult from the
            // current browse snapshot; nothing to pre-fetch here.
            return Futures.immediateFuture(LibraryResult.ofVoid(params))
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val labels = ParcelAudioBrowseLabels.fromContext(applicationContext)
            val results = ParcelAudioBrowseTree.searchItems(
                query = query,
                snapshot = currentBrowseSnapshot(),
                labels = labels,
            )
            val from = (page.coerceAtLeast(0) * pageSize.coerceAtLeast(1)).coerceAtMost(results.size)
            val to = (from + pageSize.coerceAtLeast(1)).coerceAtMost(results.size)
            return Futures.immediateFuture(
                LibraryResult.ofItemList(ImmutableList.copyOf(results.subList(from, to)), params),
            )
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> {
            val labels = ParcelAudioBrowseLabels.fromContext(applicationContext)
            val resolved = ParcelAudioBrowseTree.resolveMediaItems(
                requestedItems = mediaItems,
                snapshot = currentBrowseSnapshot(),
                labels = labels,
            ).toMutableList()
            return Futures.immediateFuture(resolved)
        }
    }

    companion object {
        private const val REQ_SESSION_ACTIVITY = 4002
    }
}
