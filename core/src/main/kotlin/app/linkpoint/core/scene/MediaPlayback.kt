@file:Suppress("ktlint:standard:filename")

package app.linkpoint.core.scene

import java.util.UUID

/**
 * Object-media (MoaP) playback — the pure state machine + resolvers (design §6,
 * Phase 5, session 267).
 *
 * Viewer behaviour pinned at official viewer cf58687 (`llviewermedia.cpp`,
 * `llvovolume.cpp`, `llmediaentry.h/.cpp`, `llpluginclassmedia.cpp`,
 * `llviewertexture.cpp`, `lltoolpie.cpp`, `mime_types.xml`):
 *
 * - One impl per (object, face): `LLViewerMedia::newMediaImpl`
 *   (`llviewermedia.cpp:274`) creates it, `addMediaImpl`
 *   (`llvovolume.cpp:3008`) attaches it to the face; a navigate reuses the
 *   existing impl, it is NOT removed and the texture is NOT cleared.
 * - Frames arrive on the idle tick (`onIdle` `:634` → `updateMedia` `:640` →
 *   every impl's `update()` `:2925`); uploads are DIRTY-RECT only
 *   (`preMediaTexUpdate` `:3057` → `doMediaTexUpdate` `:3107`, plugin shared
 *   memory, no copy). The texture is created empty, then cleared to the
 *   background colour on the first valid update (`updateMediaImage` `:3150`);
 *   the face is only switched to the media texture by `setPlaying(true)` —
 *   before the first frame it shows its own diffuse texture
 *   (`switchTexture`, `llviewertexture.cpp:3571`).
 * - `play` (`:2058`) inits the source if null, loads the URI and starts;
 *   `stop` (`:2078`) stops the plugin only (the source is kept);
 *   `pause`/`start`/`seek` (`:2088/:2101/:2114`) save the previous
 *   state/time when there is no source yet, and `loadURI` resumes it.
 * - Auto-play is a three-way AND (`isAutoPlayable` `:4091–4096`): the entry's
 *   auto_play AND `ParcelMediaAutoPlayEnable != 0` AND
 *   `MediaTentativeAutoPlay != 0` (settings.xml defaults: both 1).
 * - Texture size: entry w/h are U16, MAX 2048 (`llmediaentry.h:187–188`)
 *   enforced by REJECTION, not clamping (`setWidthPixels` `:570–576`); the GL
 *   texture is always power-of-two (`getTextureWidth/Height` return
 *   nextPowerOf2, `llpluginclassmedia.cpp:297/:302`); LOW/SLIDESHOW priority
 *   halves until ≤ 256; the texture is re-created only when mNeedsNewTexture
 *   is set or the plugin's used size changed (`updateMediaImage` `:3150`).
 * - Navigation posts to the ObjectMediaNavigate cap with exactly
 *   `{object_id, current_url, texture_index}` — NO verb field
 *   (`llmediadataclient.cpp:1049`); it is blocked when the URL fails the
 *   whitelist or the actor lacks MEDIA_PERM_INTERACT (`mediaNavigated`,
 *   `llvovolume.cpp:2835`), and a blocked navigation bounces back to the
 *   current URL, else the home URL, else fails + unloads.
 * - One plugin API for everything: `LLPluginClassMedia`; text/html →
 *   media_plugin_cef, video/audio (glob) → media_plugin_libvlc
 *   (`mime_types.xml`); there is NO separate video-only path.
 *
 * The decoder itself (WebView for text/html, ExoPlayer/MediaPlayer for
 * video (glob)) is device-gated and NOT built here: frames arrive at the seam as
 * [MediaFrame] (RGBA + dirty rect) through `ViewerSession.submitMediaFrame`,
 * and the impl state below is what the future decoder polls. Nothing here
 * draws or talks to the network.
 */
object ObjectMediaPlayback {
    /** Entry w/h ceiling, `LLMediaEntry::MAX_WIDTH_PIXELS/MAX_HEIGHT_PIXELS`. */
    const val MAX_TEXTURE_SIZE = 2048

    /** LOW/SLIDESHOW priority halves the texture until it fits this size. */
    const val LOW_PRIORITY_MAX_SIZE = 256

    /** Media textures idle this long are dropped (`MAX_INACTIVE_TIME` = 30 s). */
    const val MAX_INACTIVE_MS = 30_000L

    /**
     * Trunk default texture size when neither the entry nor the decoder
     * reports a natural size. The viewer's default size value is NOT pinned at
     * cf58687 (setSizeInternal: "if no size was requested it uses the natural
     * size, else the default" — the default itself was not captured); 1024 is
     * the trunk's choice, flagged here rather than presented as the viewer's.
     */
    const val DEFAULT_TEXTURE_SIZE = 1024

    /** `LLMediaEntry` permission bits (`llmediaentry.h:326–336`). */
    const val PERM_OWNER = 0x01
    const val PERM_GROUP = 0x02
    const val PERM_ANYONE = 0x04
    const val PERM_ALL = 0x07

    /** Which plugin binary plays this media (the `mime_types.xml` mapping). */
    enum class MediaPlugin { WEB, VIDEO, UNKNOWN }

    /** Playback state of one media impl (the viewer's `MEDIA_*` states). */
    enum class MediaPlaybackState { IDLE, LOADING, PLAYING, PAUSED, STOPPED }

    /** Smallest power of two >= [n] (n <= 1 gives 1). */
    fun nextPowerOfTwo(n: Int): Int {
        if (n <= 1) return 1
        var p = 1
        while (p < n) p = p shl 1
        return p
    }

    /**
     * The entry's w/h are valid to ingest: 0 means unset, anything over 2048
     * is REJECTED by the viewer (`setWidthPixels` returns
     * LSL_STATUS_BOUNDS_ERROR and the entry keeps its previous value) — the
     * trunk keeps the previous entry on such a value, it never clamps.
     */
    fun isValidEntrySize(widthPx: Int, heightPx: Int): Boolean = widthPx in 0..MAX_TEXTURE_SIZE && heightPx in 0..MAX_TEXTURE_SIZE

    /**
     * The GL texture size for an impl. Entry size wins when set, else the
     * decoder's natural size, else [DEFAULT_TEXTURE_SIZE]; LOW/SLIDESHOW
     * priority halves both dimensions together until the larger fits
     * [LOW_PRIORITY_MAX_SIZE]; the result is always power-of-two (the
     * viewer's GL texture is, per `getTextureWidth/Height`) and clamped to
     * [MAX_TEXTURE_SIZE]. Note `auto_scale` does NOT appear here: it rounds
     * the *plugin's* requested size, while the trunk's GL texture is PoT
     * regardless — the decoder reads the entry's `autoScale` itself.
     */
    fun resolveTextureSize(
        entryWidth: Int,
        entryHeight: Int,
        naturalWidth: Int,
        naturalHeight: Int,
        lowPriority: Boolean,
        maxTextureDimension: Int = MAX_TEXTURE_SIZE,
    ): Pair<Int, Int> {
        val effectiveMax = maxTextureDimension.coerceIn(1, MAX_TEXTURE_SIZE)
        val defaultSize = DEFAULT_TEXTURE_SIZE.coerceAtMost(effectiveMax)
        var w = if (entryWidth > 0) {
            entryWidth
        } else if (naturalWidth > 0) {
            naturalWidth
        } else {
            defaultSize
        }
        var h = if (entryHeight > 0) {
            entryHeight
        } else if (naturalHeight > 0) {
            naturalHeight
        } else {
            defaultSize
        }
        if (lowPriority) {
            while (maxOf(w, h) > LOW_PRIORITY_MAX_SIZE) {
                w = (w / 2).coerceAtLeast(1)
                h = (h / 2).coerceAtLeast(1)
            }
        }
        return nextPowerOfTwo(w).coerceAtMost(effectiveMax) to nextPowerOfTwo(h).coerceAtMost(effectiveMax)
    }

    /**
     * The viewer's `isAutoPlayable` (`llviewermedia.cpp:4091–4096`): the
     * entry's auto_play AND the parcel auto-play setting AND the tentative
     * auto-play flag. The entry's flag alone never starts playback.
     */
    fun isAutoPlayable(entry: MediaEntry, parcelMediaAutoPlayEnabled: Boolean, tentativeAutoPlay: Boolean): Boolean = entry.autoPlay && parcelMediaAutoPlayEnabled && tentativeAutoPlay

    /**
     * The `updateMediaImpl` rule (`llviewermedia.cpp:300`): on entry arrival
     * the impl navigates when the URL is set and (it is a new impl and
     * auto-playable, or it was already loaded and the URL changed) — never
     * when the update came from this viewer itself (`updateFromSelf`). An
     * empty URL unloads instead; that is the caller's branch, not this one.
     */
    fun shouldNavigateOnEntry(
        entry: MediaEntry,
        previousUrl: String,
        wasLoaded: Boolean,
        updateFromSelf: Boolean,
        parcelMediaAutoPlayEnabled: Boolean,
        tentativeAutoPlay: Boolean,
    ): Boolean {
        if (updateFromSelf) return false
        if (entry.currentUrl.isEmpty() && entry.homeUrl.isEmpty()) return false
        if (!wasLoaded) return isAutoPlayable(entry, parcelMediaAutoPlayEnabled, tentativeAutoPlay)
        return effectiveUrl(entry) != previousUrl
    }

    /** The URL an impl navigates to: the current URL, else the home URL. */
    fun effectiveUrl(entry: MediaEntry): String = entry.currentUrl.ifEmpty { entry.homeUrl }

    /**
     * Which plugin plays [url], given the Content-Type when the HEAD probe
     * has already run (null while undiscovered). http/https with no type is
     * UNKNOWN — the decoder must HEAD-probe first (`navigateInternal`);
     * data:/file:/about: are text/html; any other scheme is its own MIME type,
     * and only the "libvlc" scheme maps to video here. The "image" widgetset's
     * impl is NOT pinned at cf58687, so image (glob) is UNKNOWN, not guessed.
     */
    fun resolvePlugin(url: String, contentType: String?): MediaPlugin {
        if (contentType != null) {
            val type = contentType.substringBefore(';').trim().lowercase()
            return when {
                type == "text/html" -> MediaPlugin.WEB
                type.startsWith("video/") || type.startsWith("audio/") -> MediaPlugin.VIDEO
                else -> MediaPlugin.UNKNOWN
            }
        }
        return when (url.substringBefore(':').lowercase()) {
            "", "http", "https" -> MediaPlugin.UNKNOWN
            "data", "file", "about" -> MediaPlugin.WEB
            "libvlc" -> MediaPlugin.VIDEO
            else -> MediaPlugin.UNKNOWN
        }
    }

    /**
     * The ObjectMediaNavigate cap payload
     * (`LLObjectMediaNavigateClient::navigate`, `llmediadataclient.cpp:1049`):
     * exactly `{object_id, current_url, texture_index}` — NO verb field.
     */
    fun navigatePayload(objectId: UUID, faceIndex: Int, currentUrl: String): Map<String, Any?> = mapOf("object_id" to objectId, "current_url" to currentUrl, "texture_index" to faceIndex)

    /** The PERM_INTERACT check: the actor may interact when any bit matches their relation to the object. */
    fun permitsInteract(permsInteract: Int, isOwner: Boolean, isGroupMember: Boolean): Boolean = (permsInteract and PERM_ANYONE) != 0 ||
        (isOwner && (permsInteract and PERM_OWNER) != 0) ||
        (isGroupMember && (permsInteract and PERM_GROUP) != 0)

    /**
     * The whitelist check (`LLMediaEntry::checkCandidateUrl`): the URL passes
     * when whitelisting is off or when it matches an entry. The viewer's exact
     * match rule (prefix vs host vs glob) is NOT pinned at cf58687 — the trunk
     * treats entries as prefixes, flagged here rather than presented as the
     * viewer's rule.
     */
    fun passesWhitelist(entry: MediaEntry, candidateUrl: String): Boolean {
        if (!entry.whitelistEnable) return true
        return entry.whitelist.any { candidateUrl.startsWith(it) }
    }

    /** A navigation is allowed when it passes the whitelist AND the actor may interact. */
    fun isNavigationAllowed(entry: MediaEntry, candidateUrl: String, isOwner: Boolean, isGroupMember: Boolean): Boolean = passesWhitelist(entry, candidateUrl) && permitsInteract(entry.permsInteract, isOwner, isGroupMember)

    /**
     * First-click delivery (`LLToolPie::shouldAllowFirstMediaInteraction`,
     * `lltoolpie.cpp:1505`, via `handleMediaClick` `:1675`): a focused face
     * gets the mouseDown straight through; an unfocused face's first click
     * only focuses it, and delivers the mouseDown only when the entry's
     * first-click flag AND the shell's setting/relationship verdict
     * ([settingAllows], which already excludes the moap flag) both allow it.
     */
    fun firstClickShouldInteract(focused: Boolean, firstClickInteract: Boolean, settingAllows: Boolean): Boolean = focused || (firstClickInteract && settingAllows)

    /** One media impl: the playback state of one (object, face). */
    data class MediaImplState(
        val objectId: UUID,
        val faceIndex: Int,
        /** The viewer-local media texture id (`LLMediaEntry::getMediaID`). */
        val mediaTextureId: UUID,
        val homeUrl: String,
        /** The URL the impl is on (empty before the first navigate). */
        val currentUrl: String,
        val state: MediaPlaybackState,
        /** Saved by pause/start/seek while there is no source yet; resumed by loadURI. */
        val previousState: MediaPlaybackState? = null,
        val previousTime: Float = 0f,
        val autoLoop: Boolean,
        val widthPx: Int,
        val heightPx: Int,
        /** Resolved power-of-two GL texture size. */
        val textureWidth: Int,
        val textureHeight: Int,
        val plugin: MediaPlugin = MediaPlugin.UNKNOWN,
        /** True while no decoder source exists for this impl. */
        val hasSource: Boolean = false,
        /** The texture must be (re)created, cleared to the background colour, on the next frame. */
        val needsNewTexture: Boolean = true,
        /** First-click focus: set by the first click on this face. */
        val focused: Boolean = false,
        /** Set when a navigation failed outright and there was nothing to bounce back to. */
        val failed: Boolean = false,
        /** Background colour (ARGB) the texture is cleared to; the viewer's default is white. */
        val backgroundColorArgb: Int = 0xFFFFFFFF.toInt(),
    )

    /** A fresh impl for a face gaining media (`newMediaImpl`, `:274`). */
    fun newImpl(
        objectId: UUID,
        faceIndex: Int,
        mediaTextureId: UUID,
        entry: MediaEntry,
        maxTextureDimension: Int = MAX_TEXTURE_SIZE,
    ): MediaImplState {
        val (w, h) = resolveTextureSize(
            entryWidth = entry.widthPx,
            entryHeight = entry.heightPx,
            naturalWidth = 0,
            naturalHeight = 0,
            lowPriority = false,
            maxTextureDimension = maxTextureDimension,
        )
        return MediaImplState(
            objectId = objectId,
            faceIndex = faceIndex,
            mediaTextureId = mediaTextureId,
            homeUrl = entry.homeUrl,
            currentUrl = "",
            state = MediaPlaybackState.IDLE,
            autoLoop = entry.autoLoop,
            widthPx = entry.widthPx,
            heightPx = entry.heightPx,
            textureWidth = w,
            textureHeight = h,
        )
    }

    /**
     * Apply a newly arrived entry to an impl (the `updateMediaImpl` `:300`
     * sync). Returns null when the entry has no URL at all — the impl
     * unloads. Otherwise refreshes the entry fields, re-resolves the texture
     * size (a size change needs a new texture), and navigates when
     * [shouldNavigateOnEntry] says so.
     */
    fun onEntryArrived(
        state: MediaImplState,
        entry: MediaEntry,
        wasLoaded: Boolean,
        updateFromSelf: Boolean,
        parcelMediaAutoPlayEnabled: Boolean,
        tentativeAutoPlay: Boolean,
        maxTextureDimension: Int = MAX_TEXTURE_SIZE,
    ): MediaImplState? {
        if (entry.currentUrl.isEmpty() && entry.homeUrl.isEmpty()) return null
        val (w, h) = resolveTextureSize(
            entryWidth = entry.widthPx,
            entryHeight = entry.heightPx,
            naturalWidth = 0,
            naturalHeight = 0,
            lowPriority = false,
            maxTextureDimension = maxTextureDimension,
        )
        val navigate = shouldNavigateOnEntry(entry, state.currentUrl, wasLoaded, updateFromSelf, parcelMediaAutoPlayEnabled, tentativeAutoPlay)
        return state.copy(
            homeUrl = entry.homeUrl,
            currentUrl = if (navigate) effectiveUrl(entry) else state.currentUrl,
            state = if (navigate) MediaPlaybackState.LOADING else state.state,
            previousState = if (navigate) null else state.previousState,
            autoLoop = entry.autoLoop,
            widthPx = entry.widthPx,
            heightPx = entry.heightPx,
            textureWidth = w,
            textureHeight = h,
            needsNewTexture = state.needsNewTexture || w != state.textureWidth || h != state.textureHeight,
        )
    }

    /** `play` (`:2058`): init + load + start, unconditionally. */
    fun play(state: MediaImplState): MediaImplState = state.copy(state = MediaPlaybackState.PLAYING, previousState = null, hasSource = true)

    /** `pause` (`:2088`): with a source it pauses; without one it only remembers to pause. */
    fun pause(state: MediaImplState): MediaImplState = if (state.hasSource) {
        state.copy(state = MediaPlaybackState.PAUSED)
    } else {
        state.copy(previousState = MediaPlaybackState.PAUSED)
    }

    /** `start` (`:2101`): with a source it plays; without one it only remembers to play. */
    fun start(state: MediaImplState): MediaImplState = if (state.hasSource) {
        state.copy(state = MediaPlaybackState.PLAYING)
    } else {
        state.copy(previousState = MediaPlaybackState.PLAYING)
    }

    /** `stop` (`:2078`): stops the plugin only — the source is kept. */
    fun stop(state: MediaImplState): MediaImplState = state.copy(state = MediaPlaybackState.STOPPED)

    /** `seek` (`:2114`): the time is remembered whether or not a source exists yet. */
    fun seek(state: MediaImplState, time: Float): MediaImplState = state.copy(previousTime = time)

    /** Mark this media face as focused after the first click on an unfocused face. */
    fun focus(state: MediaImplState): MediaImplState = if (state.focused) state else state.copy(focused = true)

    /** Clear first-click focus on this media face. */
    fun unfocus(state: MediaImplState): MediaImplState = if (!state.focused) state else state.copy(focused = false)

    /**
     * `navigateTo` (`:2584`): the impl loads [url]; a plugin change needs a
     * new texture (the old frame is cleared to the background colour on the
     * next update, `updateMediaImage` `:3150`).
     */
    fun navigateTo(state: MediaImplState, url: String, plugin: MediaPlugin): MediaImplState {
        val pluginChanged = plugin != MediaPlugin.UNKNOWN && plugin != state.plugin
        return state.copy(
            currentUrl = url,
            state = MediaPlaybackState.LOADING,
            previousState = null,
            previousTime = 0f,
            plugin = if (plugin == MediaPlugin.UNKNOWN) state.plugin else plugin,
            needsNewTexture = state.needsNewTexture || pluginChanged,
        )
    }

    /** The first frame arrived: a loading impl is now playing. */
    fun onFrameArrived(state: MediaImplState): MediaImplState = if (state.state == MediaPlaybackState.LOADING) state.copy(state = MediaPlaybackState.PLAYING) else state

    /** The texture was (re)created: the next frame uploads into it directly. */
    fun onTextureCreated(state: MediaImplState): MediaImplState = state.copy(needsNewTexture = false)

    /** `unload`: the source is gone and the URLs are cleared. */
    fun unload(state: MediaImplState): MediaImplState = state.copy(state = MediaPlaybackState.IDLE, currentUrl = "", hasSource = false, previousState = null, previousTime = 0f)

    /** The plugin exited (`destroyMediaSource`): no source, new texture on the next update. */
    fun onPluginExited(state: MediaImplState): MediaImplState = state.copy(hasSource = false, needsNewTexture = true, state = MediaPlaybackState.IDLE)

    /**
     * Bounce-back (`mediaNavigateBounceBack`): returns the impl state plus the
     * URL the decoder must navigate back to — the current URL, else the home
     * URL, else null, in which case the impl fails and unloads
     * (`setMediaFailed` + `unload()`).
     */
    fun bounceBack(state: MediaImplState): Pair<MediaImplState, String?> {
        val back = state.currentUrl.ifEmpty { state.homeUrl }.ifEmpty { null }
        return if (back == null) {
            state.copy(state = MediaPlaybackState.IDLE, failed = true) to null
        } else {
            state.copy(currentUrl = back, state = MediaPlaybackState.LOADING) to back
        }
    }

    /** A decoded frame for one media face: RGBA8 pixels for the dirty rect only. */
    data class MediaFrame(
        /** Full GL texture size the rect sits in. */
        val textureWidth: Int,
        val textureHeight: Int,
        val dirtyX: Int,
        val dirtyY: Int,
        val dirtyWidth: Int,
        val dirtyHeight: Int,
        /** dirtyWidth*dirtyHeight*4 bytes, row-major RGBA8, top-left origin. */
        val rgba: ByteArray,
    ) {
        /**
         * The rect sits inside the texture and the byte count matches it.
         * The V orientation of the rect (whether dirtyY counts from the top,
         * as the plugin reports it, or the bottom) is NOT pinned at cf58687
         * and stays flagged: the trunk passes the rect through unchanged and
         * a device run must confirm which edge is up.
         */
        val isValid: Boolean
            get() = textureWidth > 0 && textureHeight > 0 &&
                dirtyWidth > 0 && dirtyHeight > 0 &&
                dirtyX >= 0 && dirtyY >= 0 &&
                dirtyX + dirtyWidth <= textureWidth &&
                dirtyY + dirtyHeight <= textureHeight &&
                rgba.size == dirtyWidth * dirtyHeight * 4

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is MediaFrame) return false
            return textureWidth == other.textureWidth && textureHeight == other.textureHeight &&
                dirtyX == other.dirtyX && dirtyY == other.dirtyY &&
                dirtyWidth == other.dirtyWidth && dirtyHeight == other.dirtyHeight &&
                rgba.contentEquals(other.rgba)
        }

        override fun hashCode(): Int {
            var result = textureWidth
            result = 31 * result + textureHeight
            result = 31 * result + dirtyX
            result = 31 * result + dirtyY
            result = 31 * result + dirtyWidth
            result = 31 * result + dirtyHeight
            result = 31 * result + rgba.contentHashCode()
            return result
        }
    }

    /** One frame event, queued for the render thread to upload. */
    data class MediaFrameEvent(val objectId: UUID, val faceIndex: Int, val frame: MediaFrame)
}
