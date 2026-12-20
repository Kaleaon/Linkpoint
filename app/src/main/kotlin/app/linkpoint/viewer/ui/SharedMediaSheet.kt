package app.linkpoint.viewer.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.view.ViewGroup
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.OptIn
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.audio.StreamUrlResolver
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.MediaEntry
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaImplState
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaPlaybackState
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaPlugin
import app.linkpoint.core.scene.PickHit
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.data.GridWebViewStorageManager
import app.linkpoint.viewer.input.WorldInputController
import app.linkpoint.viewer.locale.WebViewLocaleGuard
import app.linkpoint.viewer.media.MediaPlayerRole
import app.linkpoint.viewer.net.ParcelMediaHttpGuard
import app.linkpoint.viewer.theme.LinkpointColors
import app.linkpoint.viewer.theme.LocalLinkpoint
import app.linkpoint.viewer.theme.LocalLinkpointLayout
import app.linkpoint.viewer.theme.LocalLinkpointLook
import app.linkpoint.viewer.ui.components.AccessibleControlsDefaults
import app.linkpoint.viewer.ui.components.HapticEffect
import app.linkpoint.viewer.ui.components.LinkpointLoadingLayout
import app.linkpoint.viewer.ui.components.LinkpointLoadingState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import app.linkpoint.viewer.ui.components.SkinSlider
import app.linkpoint.viewer.ui.components.SliderHapticTracker
import app.linkpoint.viewer.ui.components.ThemedBottomSheet
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.UiInteractionSound
import app.linkpoint.viewer.ui.components.applyThemedWebViewSurface
import app.linkpoint.viewer.ui.components.linkpointAssertiveAlert
import app.linkpoint.viewer.ui.components.linkpointPoliteStatus
import app.linkpoint.viewer.ui.components.rememberHapticPerformer
import app.linkpoint.viewer.ui.components.rememberUiAudioPerformer
import app.linkpoint.viewer.ui.components.worldTextInputFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.net.UnknownHostException
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Pure, unit-testable rules for resolving per-face Shared Media (MOAP) entries, enforcing
 * `firstClickInteract`, `MediaEntry.controls` (STANDARD vs MINI), `permsControl`, and mapping
 * probed Content-Type headers into [ObjectMediaPlayback.resolvePlugin].
 */
object SharedMediaLogic {
    const val CONTROLS_STANDARD: Int = 0
    const val CONTROLS_MINI: Int = 1

    data class ResolvedMediaFace(
        val faceIndex: Int,
        val entry: MediaEntry,
        val isPickedFace: Boolean,
    )

    /** Returns every face on [obj] that carries a non-null [MediaEntry], in face-index order. */
    fun listMediaFaces(obj: SimObject): List<Pair<Int, MediaEntry>> = obj.mediaEntries.mapIndexedNotNull { index, entry ->
        entry?.let { index to it }
    }

    /**
     * Scans a linkset (root prim + child prims from [SceneStore.members]) for the first prim face
     * carrying a [MediaEntry], returning `(prim, faceIndex)` or `null` if none exists.
     */
    fun findFirstLinksetMediaFace(scene: SceneStore, rootLocalId: Long): Pair<SimObject, Int>? {
        val root = scene.get(rootLocalId) ?: return null
        for (member in scene.members(root)) {
            val firstFace = listMediaFaces(member).firstOrNull()
            if (firstFace != null) {
                return member to firstFace.first
            }
        }
        return null
    }

    /**
     * Builds a synthetic [PickHit] at the center of [faceIndex] on [mediaObj] for HUD menu
     * Shared Media activation, transforming center surface coordinates `st = (0.5, 0.5)` through
     * the face's [TextureEntry] appearance via [HudLayout.stCoords].
     */
    fun buildHudMenuMediaPickHit(mediaObj: SimObject, faceIndex: Int): PickHit {
        val centerSt = Vec3(0.5f, 0.5f, 0f)
        val centerUv = HudLayout.stCoords(
            u = centerSt.x,
            v = centerSt.y,
            app = mediaObj.textures?.face(faceIndex),
        )
        return PickHit(
            obj = mediaObj,
            distance = 0f,
            worldPoint = Vec3.ZERO,
            localPoint = Vec3.ZERO,
            faceIndex = faceIndex,
            uv = centerUv,
            isAvatar = false,
            fullId = mediaObj.fullId,
            st = centerSt,
        )
    }

    /**
     * Resolves the best Shared Media face for a picked prim: prefers [pickedFaceIndex] when that
     * face has a [MediaEntry], otherwise falls back to the first media face on [obj].
     */
    fun resolveMediaFace(obj: SimObject, pickedFaceIndex: Int): ResolvedMediaFace? {
        val pickedEntry = obj.mediaEntries.getOrNull(pickedFaceIndex)
        if (pickedEntry != null) {
            return ResolvedMediaFace(
                faceIndex = pickedFaceIndex,
                entry = pickedEntry,
                isPickedFace = true,
            )
        }
        val first = listMediaFaces(obj).firstOrNull() ?: return null
        return ResolvedMediaFace(
            faceIndex = first.first,
            entry = first.second,
            isPickedFace = false,
        )
    }

    /** Outcome of evaluating a user tap on a prim face for Shared Media interaction. */
    sealed interface SharedMediaTapDecision {
        /** Open [SharedMediaSheet] immediately for [face]. */
        data class OpenSheet(val face: ResolvedMediaFace) : SharedMediaTapDecision

        /** Focus the unfocused `firstClickInteract = false` media face and consume the tap. */
        data class FocusFace(val faceIndex: Int, val entry: MediaEntry) : SharedMediaTapDecision

        /** Do not handle as Shared Media; clear media focus and fall through to normal click/touch. */
        data object Fallthrough : SharedMediaTapDecision
    }

    /**
     * Evaluates whether a Quick-Touch tap on [pickedFaceIndex] should open the Shared Media sheet
     * directly via [ObjectMediaPlayback.firstClickShouldInteract]. Only applies when the tapped
     * face itself carries a [MediaEntry] and [settingAllows] is true.
     */
    fun shouldOpenSharedMediaOnFirstClick(
        obj: SimObject,
        pickedFaceIndex: Int,
        mediaImpl: MediaImplState?,
        settingAllows: Boolean = true,
    ): ResolvedMediaFace? {
        if (!settingAllows) return null
        val entry = obj.mediaEntries.getOrNull(pickedFaceIndex) ?: return null
        val shouldInteract = ObjectMediaPlayback.firstClickShouldInteract(
            focused = mediaImpl?.focused == true,
            firstClickInteract = entry.firstClickInteract,
            settingAllows = settingAllows,
        )
        return if (shouldInteract) {
            ResolvedMediaFace(
                faceIndex = pickedFaceIndex,
                entry = entry,
                isPickedFace = true,
            )
        } else {
            null
        }
    }

    /**
     * Evaluates whether a tap on [pickedFaceIndex] should focus an unfocused
     * `firstClickInteract = false` Shared Media face (first tap of the Second Life two-tap flow)
     * instead of opening the sheet or falling through to LSL touch.
     */
    fun shouldFocusSharedMediaOnFirstClick(
        obj: SimObject,
        pickedFaceIndex: Int,
        mediaImpl: MediaImplState?,
        settingAllows: Boolean = true,
    ): ResolvedMediaFace? {
        if (!settingAllows) return null
        val entry = obj.mediaEntries.getOrNull(pickedFaceIndex) ?: return null
        val shouldInteract = ObjectMediaPlayback.firstClickShouldInteract(
            focused = mediaImpl?.focused == true,
            firstClickInteract = entry.firstClickInteract,
            settingAllows = settingAllows,
        )
        return if (!shouldInteract) {
            ResolvedMediaFace(
                faceIndex = pickedFaceIndex,
                entry = entry,
                isPickedFace = true,
            )
        } else {
            null
        }
    }

    /**
     * Evaluates a two-tap Shared Media interaction on [pickedFaceIndex]:
     * - When [mediaEnabled] is false, always returns [SharedMediaTapDecision.Fallthrough].
     * - When the face qualifies for immediate interaction (either `firstClickInteract = true` or
     *   already focused), returns [SharedMediaTapDecision.OpenSheet].
     * - When [mediaEnabled] is true and the face has an unfocused `firstClickInteract = false`
     *   [MediaEntry], returns [SharedMediaTapDecision.FocusFace].
     * - When the face has no [MediaEntry], returns [SharedMediaTapDecision.Fallthrough].
     */
    fun evaluateMediaTap(
        obj: SimObject,
        pickedFaceIndex: Int,
        mediaImpl: MediaImplState?,
        mediaEnabled: Boolean,
    ): SharedMediaTapDecision {
        if (!mediaEnabled) return SharedMediaTapDecision.Fallthrough
        val resolved = shouldOpenSharedMediaOnFirstClick(
            obj = obj,
            pickedFaceIndex = pickedFaceIndex,
            mediaImpl = mediaImpl,
            settingAllows = true,
        )
        if (resolved != null) return SharedMediaTapDecision.OpenSheet(resolved)
        val entry = obj.mediaEntries.getOrNull(pickedFaceIndex)
        return if (entry != null) {
            SharedMediaTapDecision.FocusFace(pickedFaceIndex, entry)
        } else {
            SharedMediaTapDecision.Fallthrough
        }
    }

    /** True when the actor satisfies [MediaEntry.permsControl] for this media face. */
    fun canControlMedia(entry: MediaEntry, isOwner: Boolean, isGroupMember: Boolean): Boolean = ObjectMediaPlayback.permitsInteract(entry.permsControl, isOwner, isGroupMember)

    /**
     * True when URL editing and navigation controls (Back, Forward, Home, Reload) should be
     * interactive: requires `controls == CONTROLS_STANDARD` AND [canControlMedia].
     */
    fun canEditUrlOrNavigate(entry: MediaEntry, isOwner: Boolean, isGroupMember: Boolean): Boolean = entry.controls == CONTROLS_STANDARD && canControlMedia(entry, isOwner, isGroupMember)

    /** Active URL to display/load: live impl URL when present, else [ObjectMediaPlayback.effectiveUrl]. */
    fun activeUrlFor(entry: MediaEntry, mediaImpl: MediaImplState?): String = mediaImpl?.currentUrl?.takeIf { it.isNotBlank() } ?: ObjectMediaPlayback.effectiveUrl(entry)

    /**
     * Normalizes user-typed URLs: trims whitespace and prepends `https://` when no scheme is
     * specified. Rejects blank input by returning `""`.
     */
    fun normalizeUserUrl(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.contains("://") || trimmed.startsWith("about:", ignoreCase = true) || trimmed.startsWith("data:", ignoreCase = true)) {
            trimmed
        } else {
            "https://$trimmed"
        }
    }

    /** True when [url] is the literal `about:blank` document. */
    fun isAboutBlank(url: String): Boolean = url.trim().equals("about:blank", ignoreCase = true)

    /** True when [url] uses an `http://` or `https://` scheme suitable for OkHttp HEAD probing or external browser launch. */
    fun isHttpOrHttps(url: String): Boolean {
        val trimmed = url.trim()
        return trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
    }

    /**
     * Normalizes a probed `Content-Type` header so HLS playlists (`application/vnd.apple.mpegurl`,
     * `application/x-mpegurl`) map cleanly into [ObjectMediaPlayback.resolvePlugin] as video.
     */
    fun normalizeContentTypeForPlugin(rawContentType: String?): String? {
        if (rawContentType.isNullOrBlank()) return null
        val mime = rawContentType.substringBefore(';').trim().lowercase(Locale.ROOT)
        return when (mime) {
            "application/vnd.apple.mpegurl",
            "application/x-mpegurl",
            -> "video/x-mpegurl"

            "application/xhtml+xml" -> "text/html"

            else -> rawContentType
        }
    }

    /**
     * Fallback MIME hint used only when an HTTP/HTTPS HEAD probe fails or returns an unknown
     * content type (e.g. servers that reject HEAD with 405).
     */
    fun fallbackContentTypeForUrl(url: String): String? {
        if (!isHttpOrHttps(url)) return null
        val path = url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        return when {
            path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".m3u8") ||
                path.endsWith(".mov") || path.endsWith(".mkv") || path.endsWith(".m4v") -> "video/mp4"

            path.endsWith(".mp3") || path.endsWith(".ogg") || path.endsWith(".aac") ||
                path.endsWith(".flac") || path.endsWith(".wav") || path.endsWith(".m4a") -> "audio/mpeg"

            else -> "text/html"
        }
    }

    /**
     * Resolves the plugin for [url] given an optional probed [rawContentType], delegating to
     * [ObjectMediaPlayback.resolvePlugin] and falling back cleanly when HEAD probing yields
     * [MediaPlugin.UNKNOWN] for an HTTP/HTTPS URL.
     */
    fun resolvePluginWithFallback(url: String, rawContentType: String?): Pair<MediaPlugin, String?> {
        val normalized = normalizeContentTypeForPlugin(rawContentType)
        val direct = ObjectMediaPlayback.resolvePlugin(url, normalized)
        if (direct != MediaPlugin.UNKNOWN) return direct to normalized
        val fallbackMime = fallbackContentTypeForUrl(url) ?: return MediaPlugin.UNKNOWN to normalized
        return ObjectMediaPlayback.resolvePlugin(url, fallbackMime) to fallbackMime
    }

    /** Human-readable playback state label for `ObjectDetailsSummary` and media badges. */
    fun formatPlaybackState(state: MediaPlaybackState?): String = when (state) {
        MediaPlaybackState.LOADING -> "Loading"
        MediaPlaybackState.PLAYING -> "Playing"
        MediaPlaybackState.PAUSED -> "Paused"
        MediaPlaybackState.STOPPED -> "Stopped"
        MediaPlaybackState.IDLE, null -> "Idle"
    }

    /** Localized playback state label resource; English defaults match [formatPlaybackState]. */
    @StringRes
    fun playbackStateLabelRes(state: MediaPlaybackState?): Int = when (state) {
        MediaPlaybackState.LOADING -> R.string.world_shared_media_state_loading
        MediaPlaybackState.PLAYING -> R.string.world_shared_media_state_playing
        MediaPlaybackState.PAUSED -> R.string.world_shared_media_state_paused
        MediaPlaybackState.STOPPED -> R.string.world_shared_media_state_stopped
        MediaPlaybackState.IDLE, null -> R.string.world_shared_media_state_idle
    }

    /** Formats a millisecond playback position as `MM:SS` (or `H:MM:SS` when >= 1 hour). */
    fun formatMediaTimestamp(positionMs: Long): String = LocaleFormatters.formatMediaDuration(positionMs)

    /** Display URL stripped of scheme prefix for compact address bar readouts. */
    fun formatDisplayUrl(url: String): String = url.removePrefix("https://").removePrefix("http://").ifBlank { "—" }

    /** True if [url] uses an allowed WebView navigation scheme (`http://`, `https://`, or `about:blank`). */
    fun isAllowedWebViewScheme(url: String): Boolean {
        val trimmed = url.trim()
        return isHttpOrHttps(trimmed) || isAboutBlank(trimmed)
    }

    /**
     * Returns whether WebView media playback must require a user gesture. When Android System
     * WebView does not support [WebViewFeature.MUTE_AUDIO], autoplay is gated behind a user
     * gesture to satisfy WCAG 2.2 SC 1.4.2 (Technique G171).
     */
    fun mediaPlaybackRequiresUserGesture(supportsNativeMute: Boolean): Boolean = !supportsNativeMute

    /**
     * Guarded JavaScript fallback that mutes or unmutes same-origin `<audio>` and `<video>`
     * elements when [WebViewFeature.MUTE_AUDIO] is unavailable (WCAG 2.2 SC 1.4.2, Technique G170).
     */
    fun buildWebViewMuteFallbackScript(muted: Boolean): String = "(function(){try{document.querySelectorAll('audio,video').forEach(function(el){el.muted=$muted;});}catch(e){}})();"
}

/**
 * SSRF guard for Shared Media (MOAP) WebView loads, navigations, bounce-backs, and subresource
 * requests. Enforces `http://`/`https://` schemes, [StreamUrlResolver.isPlayableHttpUrl], and
 * [ParcelMediaHttpGuard.PublicOnlyDns] resolution so private, loopback, link-local, CGNAT, ULA,
 * and multicast targets cannot be reached from untrusted prim media.
 */
internal object SharedMediaWebViewGuard {
    internal val defaultPublicOnlyDns: Dns = ParcelMediaHttpGuard.PublicOnlyDns()

    /**
     * Fast, non-blocking syntactic check for main-thread navigation / load guards: allows
     * `about:blank` or HTTP(S) URLs that pass [StreamUrlResolver.isPlayableHttpUrl].
     */
    fun isSyntacticallyAllowedNavigationUrl(url: String): Boolean {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return false
        if (SharedMediaLogic.isAboutBlank(trimmed)) return true
        return SharedMediaLogic.isHttpOrHttps(trimmed) && StreamUrlResolver.isPlayableHttpUrl(trimmed)
    }

    /**
     * Full SSRF check for HTTP(S) URLs: validates scheme, [StreamUrlResolver.isPlayableHttpUrl],
     * and DNS resolution via [ParcelMediaHttpGuard.PublicOnlyDns]. Must be called off the UI thread.
     */
    fun isAllowedPublicHttpUrl(
        url: String,
        dns: Dns = defaultPublicOnlyDns,
    ): Boolean {
        val trimmed = url.trim()
        if (!SharedMediaLogic.isHttpOrHttps(trimmed)) return false
        if (!StreamUrlResolver.isPlayableHttpUrl(trimmed)) return false
        val host = trimmed.toHttpUrlOrNull()?.host?.takeIf { it.isNotBlank() } ?: return false
        return try {
            dns.lookup(host).isNotEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Validates a `WebViewClient.shouldInterceptRequest` URL (main-frame or subresource).
     * Rejects any non-`http`/`https` scheme (including `data:` and `file:`) and any host whose
     * resolved addresses fail [ParcelMediaHttpGuard.PublicOnlyDns].
     */
    fun isAllowedInterceptRequestUrl(
        url: String?,
        dns: Dns = defaultPublicOnlyDns,
    ): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return false
        return isAllowedPublicHttpUrl(trimmed, dns)
    }

    /** Empty HTTP 403 response returned by `shouldInterceptRequest` for blocked targets. */
    fun blockedWebResourceResponse(): WebResourceResponse = WebResourceResponse(
        "text/plain",
        "UTF-8",
        403,
        "Forbidden",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0)),
    )
}

/**
 * Lightweight OkHttp `HEAD` prober for Shared Media HTTP/HTTPS URLs. Reuses [ParcelMediaHttpGuard]
 * so private/loopback SSRF targets and non-HTTP(S) schemes (`data:`, `file:`) are blocked before probing.
 */
internal object SharedMediaProber {
    internal const val USER_AGENT = "Linkpoint-Android/2.0 (SecondLife; ExoPlayer/Media3)"

    private val client: OkHttpClient by lazy {
        ParcelMediaHttpGuard.newMediaOkHttpClientBuilder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(6, TimeUnit.SECONDS)
            .build()
    }

    data class ProbeResult(
        val contentType: String?,
        val plugin: MediaPlugin,
        val blockedByGuard: Boolean = false,
    )

    suspend fun probe(
        url: String,
        dns: Dns = SharedMediaWebViewGuard.defaultPublicOnlyDns,
        httpClient: OkHttpClient = client,
    ): ProbeResult {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) {
            return ProbeResult(contentType = null, plugin = MediaPlugin.UNKNOWN)
        }
        if (SharedMediaLogic.isAboutBlank(trimmed)) {
            return ProbeResult(contentType = null, plugin = MediaPlugin.WEB)
        }
        if (!SharedMediaLogic.isHttpOrHttps(trimmed) || !StreamUrlResolver.isPlayableHttpUrl(trimmed)) {
            return ProbeResult(contentType = null, plugin = MediaPlugin.UNKNOWN, blockedByGuard = true)
        }
        return withContext(Dispatchers.IO) {
            if (!SharedMediaWebViewGuard.isAllowedPublicHttpUrl(trimmed, dns)) {
                return@withContext ProbeResult(contentType = null, plugin = MediaPlugin.UNKNOWN, blockedByGuard = true)
            }
            val req = Request.Builder()
                .url(trimmed)
                .head()
                .header("User-Agent", USER_AGENT)
                .build()
            var rawContentType: String? = null
            var blocked = false
            try {
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful || resp.code in 300..399) {
                        rawContentType = resp.header("Content-Type")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: app.linkpoint.viewer.net.BlockedMediaTargetException) {
                blocked = true
            } catch (_: UnknownHostException) {
                blocked = true
            } catch (_: Exception) {
                // Fall back to extension/web heuristic when HEAD is rejected or unreachable.
            }
            if (blocked) {
                ProbeResult(contentType = null, plugin = MediaPlugin.UNKNOWN, blockedByGuard = true)
            } else {
                val (plugin, effectiveMime) = SharedMediaLogic.resolvePluginWithFallback(trimmed, rawContentType)
                ProbeResult(contentType = effectiveMime, plugin = plugin)
            }
        }
    }
}

internal fun isWebViewMuteAudioSupported(): Boolean = runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO) }.getOrDefault(false)

internal fun applySharedMediaWebViewMute(
    webView: WebView,
    muted: Boolean,
    supportsNativeMute: Boolean = isWebViewMuteAudioSupported(),
) {
    val nativeMuted =
        supportsNativeMute &&
            runCatching {
                if (WebViewFeature.isFeatureSupported(WebViewFeature.MUTE_AUDIO)) {
                    WebViewCompat.setAudioMuted(webView, muted)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
    if (!nativeMuted) {
        val _ = runCatching {
            webView.evaluateJavascript(SharedMediaLogic.buildWebViewMuteFallbackScript(muted), null)
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
internal fun configureSharedMediaWebView(webView: WebView) {
    webView.settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        setGeolocationEnabled(false)
        safeBrowsingEnabled = true
        loadWithOverviewMode = true
        useWideViewPort = true
        mediaPlaybackRequiresUserGesture = SharedMediaLogic.mediaPlaybackRequiresUserGesture(
            supportsNativeMute = isWebViewMuteAudioSupported(),
        )
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
    }
}

internal const val SHARED_MEDIA_VIDEO_SCRIM_TOP_ALPHA: Float = 0.80f
internal const val SHARED_MEDIA_VIDEO_SCRIM_BOTTOM_ALPHA: Float = 0.92f

/**
 * Pure, unit-testable color tokens for the shared media video bottom overlay scrim and ink.
 *
 * The decorative top feather fades from [featherTop] (`alpha = 0f`) into [scrimTop] strictly
 * outside the text bounds so the title and timestamp labels always sit over [scrimTop]..
 * [scrimBottom] (`alpha >= 0.80f`) using [titleColor] and [timestampColor] (`onOverlayScrim`).
 */
internal data class SharedMediaVideoOverlayColors(
    val featherTop: Color,
    val scrimTop: Color,
    val scrimBottom: Color,
    val titleColor: Color,
    val timestampColor: Color,
)

/** Resolves the shared media video overlay scrim and ink tokens from [extra]. */
internal fun resolveSharedMediaVideoOverlayColors(
    extra: LinkpointColors,
): SharedMediaVideoOverlayColors = SharedMediaVideoOverlayColors(
    featherTop = extra.overlayScrim.copy(alpha = 0f),
    scrimTop = extra.overlayScrim.copy(alpha = SHARED_MEDIA_VIDEO_SCRIM_TOP_ALPHA),
    scrimBottom = extra.overlayScrim.copy(alpha = SHARED_MEDIA_VIDEO_SCRIM_BOTTOM_ALPHA),
    titleColor = extra.onOverlayScrim,
    timestampColor = extra.onOverlayScrim,
)

/**
 * Native Android Shared Media (MOAP) bottom sheet modal.
 *
 * Hosts an embedded Android [WebView] for HTML web pages and a Media3 [ExoPlayer]
 * [PlayerView] for video and audio streams. Enforces [MediaEntry.controls],
 * [MediaEntry.permsControl], [MediaEntry.permsInteract], and whitelist bounce-back rules via
 * [ViewerSession.onMediaLocationChanged].
 */
@OptIn(UnstableApi::class)
@kotlin.OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SharedMediaSheet(
    host: ViewerHost,
    hit: PickHit,
    initialFaceIndex: Int,
    onFocusCamera: (Vec3) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    isHud: Boolean = false,
) {
    val session = host.session
    val cs = MaterialTheme.colorScheme
    val lp = LocalLinkpoint.current
    val layout = LocalLinkpointLayout.current
    val ctx = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()

    val propsMap by session.objectProperties.collectAsState()
    val knownNames by session.knownNames.collectAsState()
    val groups by session.groups.collectAsState()
    val audioSettings by host.audioSettings.collectAsState()
    val rlvaEnabled by host.rlvaEnabled.collectAsState()
    val rlvaRestrictions by session.rlvaRestrictions.collectAsState()
    val quantizedAgentPos by rememberRlvaReachAgentPosition(session.agentPosition)
    val activeGridCacheKey by host.activeGridCacheKey.collectAsState()

    val obj = hit.obj
    val targetId = hit.fullId ?: obj.fullId
    val liveObj = remember(targetId, obj) {
        targetId?.let { session.scene.findByFullId(it) } ?: obj
    }
    val props = (targetId?.let { propsMap[it] }) ?: session.objectPropertiesFor(obj.localId, targetId)
    val ownerId = props?.ownerId ?: liveObj.ownerId
    val creatorId = props?.creatorId
    val groupId = props?.groupId

    LaunchedEffect(obj.localId, targetId) {
        session.requestObjectProperties(obj.localId, targetId)
    }
    LaunchedEffect(ownerId, creatorId) {
        if (ownerId != null) session.requestAgentName(ownerId)
        if (creatorId != null) session.requestAgentName(creatorId)
    }

    val mediaFaces = remember(liveObj.mediaEntries) { SharedMediaLogic.listMediaFaces(liveObj) }
    var activeFaceIndex by remember(targetId, initialFaceIndex) {
        mutableIntStateOf(
            if (liveObj.mediaEntries.getOrNull(initialFaceIndex) != null) {
                initialFaceIndex
            } else {
                mediaFaces.firstOrNull()?.first ?: initialFaceIndex
            },
        )
    }
    val activeEntry = liveObj.mediaEntries.getOrNull(activeFaceIndex)
        ?: mediaFaces.firstOrNull()?.second
        ?: MediaEntry()

    val selfId = session.selfId
    val isOwner = selfId != null && ownerId != null && selfId == ownerId
    val isGroupMember = groupId != null && groupId != UUID(0, 0) && groups.any { it.id == groupId }
    val canControl = SharedMediaLogic.canControlMedia(activeEntry, isOwner, isGroupMember)
    val canNavigate = SharedMediaLogic.canEditUrlOrNavigate(activeEntry, isOwner, isGroupMember)

    val displayName = resolveObjectDisplayName(liveObj, props, knownNames)
    val ownerName = resolveObjectOwnerName(liveObj, props, knownNames)
    val creatorName = creatorId?.let { id ->
        if (id.mostSignificantBits == 0L && id.leastSignificantBits == 0L) {
            "—"
        } else {
            knownNames[id]?.takeIf { it.isNotBlank() } ?: "—"
        }
    } ?: "—"

    var implState by remember(targetId, activeFaceIndex) {
        mutableStateOf(targetId?.let { session.mediaImplFor(it, activeFaceIndex) })
    }
    var activeUrl by remember(targetId, activeFaceIndex) {
        mutableStateOf(SharedMediaLogic.activeUrlFor(activeEntry, implState))
    }
    var urlInput by remember(targetId, activeFaceIndex) { mutableStateOf(activeUrl) }
    var resolvedPlugin by remember(targetId, activeFaceIndex) { mutableStateOf(MediaPlugin.UNKNOWN) }
    var probing by remember(targetId, activeFaceIndex) { mutableStateOf(false) }
    var activeStatus by remember(targetId, activeFaceIndex) { mutableStateOf<SharedMediaStatus?>(null) }
    var showDetails by remember(targetId) { mutableStateOf(false) }
    var isMuted by remember(targetId) { mutableStateOf(false) }
    var isPlaying by remember(targetId, activeFaceIndex) {
        mutableStateOf(implState?.state != MediaPlaybackState.PAUSED && implState?.state != MediaPlaybackState.STOPPED)
    }
    var webCanGoBack by remember(targetId, activeFaceIndex) { mutableStateOf(false) }
    var webCanGoForward by remember(targetId, activeFaceIndex) { mutableStateOf(false) }
    var pageTitle by remember(targetId, activeFaceIndex) { mutableStateOf<String?>(null) }
    var exoPositionMs by remember(targetId, activeFaceIndex) { mutableLongStateOf(0L) }
    var exoDurationMs by remember(targetId, activeFaceIndex) { mutableLongStateOf(0L) }
    var isScrubbing by remember(targetId, activeFaceIndex) { mutableStateOf(false) }
    var scrubPositionFraction by remember(targetId, activeFaceIndex) { mutableFloatStateOf(0f) }
    var reloadNonce by remember(targetId, activeFaceIndex) { mutableIntStateOf(0) }
    var webViewGeneration by remember(targetId, activeFaceIndex) { mutableIntStateOf(0) }
    var lastBounceBackUrl by remember(targetId, activeFaceIndex) { mutableStateOf<String?>(null) }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var exoPlayerRef by remember { mutableStateOf<ExoPlayer?>(null) }

    fun refreshImpl() {
        implState = targetId?.let { session.mediaImplFor(it, activeFaceIndex) }
    }

    fun performReloadOrRetry() {
        val previousTarget = activeStatus?.recoveryTarget
        activeStatus = null
        if (resolvedPlugin == MediaPlugin.WEB) {
            val wv = webViewRef
            if (previousTarget == SharedMediaRecoveryTarget.WEBVIEW_REMOUNT || wv == null) {
                webViewGeneration++
                reloadNonce++
            } else {
                wv.reload()
            }
        } else {
            reloadNonce++
        }
        if (targetId != null && canControl) {
            session.playObjectMedia(targetId, activeFaceIndex)
            refreshImpl()
        }
        isPlaying = true
    }

    fun openExternalUrl() {
        if (!SharedMediaLogic.isHttpOrHttps(activeUrl)) return
        scope.launch {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, activeUrl.toUri()).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(intent)
            }.onFailure {
                activeStatus = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_no_browser)
            }
        }
    }

    fun stopAllPlayback() {
        if (targetId != null) {
            session.stopObjectMedia(targetId, activeFaceIndex)
            refreshImpl()
        }
        isPlaying = false
        exoPlayerRef?.let { exo ->
            exo.playWhenReady = false
            exo.stop()
        }
        webViewRef?.let { wv ->
            wv.stopLoading()
            wv.onPause()
        }
    }

    // Automatically close and release players if the object leaves the region.
    LaunchedEffect(targetId) {
        if (targetId == null) return@LaunchedEffect
        while (true) {
            delay(1000L)
            if (session.scene.findByFullId(targetId) == null) {
                stopAllPlayback()
                onDismiss()
                return@LaunchedEffect
            }
        }
    }

    DisposableEffect(host.worldInput) {
        onDispose {
            host.worldInput.textInputFocused = false
        }
    }

    // Stop playback cleanly whenever the sheet leaves composition.
    DisposableEffect(targetId, activeFaceIndex) {
        onDispose {
            if (targetId != null) {
                session.stopObjectMedia(targetId, activeFaceIndex)
            }
        }
    }

    // Probe the active URL with OkHttp HEAD and dispatch navigateObjectMedia + playObjectMedia.
    LaunchedEffect(activeUrl, activeFaceIndex, reloadNonce) {
        if (activeUrl.isBlank()) {
            resolvedPlugin = MediaPlugin.UNKNOWN
            probing = false
            return@LaunchedEffect
        }
        probing = true
        val probe = SharedMediaProber.probe(activeUrl)
        probing = false
        if (probe.blockedByGuard) {
            resolvedPlugin = MediaPlugin.UNKNOWN
            activeStatus = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_non_public_address)
            webViewRef?.stopLoading()
            return@LaunchedEffect
        }
        resolvedPlugin = probe.plugin
        if (targetId != null) {
            session.navigateObjectMedia(targetId, activeFaceIndex, activeUrl, probe.contentType)
            if (isPlaying) {
                session.playObjectMedia(targetId, activeFaceIndex)
            }
            refreshImpl()
        }
        if (probe.plugin == MediaPlugin.WEB && SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl(activeUrl)) {
            webViewRef?.loadUrlWithAppLocale(activeUrl, host)
        }
    }

    // Poll ExoPlayer playback position for the timeline scrubber.
    LaunchedEffect(exoPlayerRef, resolvedPlugin) {
        val exo = exoPlayerRef ?: return@LaunchedEffect
        if (resolvedPlugin != MediaPlugin.VIDEO) return@LaunchedEffect
        while (true) {
            val dur = exo.duration.coerceAtLeast(0L)
            val pos = exo.currentPosition.coerceAtLeast(0L)
            exoDurationMs = dur
            if (!isScrubbing) {
                exoPositionMs = pos
            }
            delay(400L)
        }
    }

    // Target volume for ExoPlayer; ducking and mute synchronization are handled by MediaOverlayAudioBinder.
    val targetVolume = if (isMuted) 0f else audioSettings.effectiveMediaVolume.coerceIn(0f, 1f)

    fun handleBounceBack(bounceUrl: String) {
        if (!SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl(bounceUrl)) {
            lastBounceBackUrl = null
            resolvedPlugin = MediaPlugin.UNKNOWN
            activeStatus = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_non_public_address)
            stopAllPlayback()
            refreshImpl()
            return
        }
        if (SharedMediaLogic.isAboutBlank(bounceUrl)) {
            lastBounceBackUrl = bounceUrl
            activeStatus = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_whitelist_bounce)
            activeUrl = bounceUrl
            urlInput = bounceUrl
            webViewRef?.loadUrl(bounceUrl)
            refreshImpl()
            return
        }
        scope.launch {
            val allowed = withContext(Dispatchers.IO) {
                SharedMediaWebViewGuard.isAllowedPublicHttpUrl(bounceUrl)
            }
            if (!allowed) {
                lastBounceBackUrl = null
                resolvedPlugin = MediaPlugin.UNKNOWN
                activeStatus = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_non_public_address)
                stopAllPlayback()
                refreshImpl()
            } else {
                lastBounceBackUrl = bounceUrl
                activeStatus = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_whitelist_bounce)
                activeUrl = bounceUrl
                urlInput = bounceUrl
                webViewRef?.loadUrlWithAppLocale(bounceUrl, host)
                refreshImpl()
            }
        }
    }

    fun navigateFromControls(rawCandidate: String) {
        if (!canNavigate) {
            activeStatus = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_navigation_disabled)
            return
        }
        val normalized = SharedMediaLogic.normalizeUserUrl(rawCandidate)
        if (normalized.isEmpty()) return
        focusManager.clearFocus()
        if (!SharedMediaLogic.isAllowedWebViewScheme(normalized)) {
            activeStatus = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_unsupported_scheme)
            return
        }
        if (!SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl(normalized)) {
            activeStatus = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_non_public_address)
            return
        }
        if (targetId != null) {
            when (val res = session.onMediaLocationChanged(targetId, activeFaceIndex, normalized, isOwner, isGroupMember)) {
                ViewerSession.MediaNavigateResult.Allowed -> {
                    lastBounceBackUrl = null
                    activeStatus = null
                    activeUrl = normalized
                    urlInput = normalized
                    isPlaying = true
                    reloadNonce++
                    refreshImpl()
                }

                is ViewerSession.MediaNavigateResult.BounceBack -> {
                    handleBounceBack(res.url)
                }

                ViewerSession.MediaNavigateResult.Failed -> {
                    activeStatus = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_navigation_blocked)
                    stopAllPlayback()
                    refreshImpl()
                }
            }
        } else {
            activeStatus = null
            activeUrl = normalized
            urlInput = normalized
            isPlaying = true
            reloadNonce++
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ThemedBottomSheet(
        onDismissRequest = {
            stopAllPlayback()
            onDismiss()
        },
        title = displayName,
        paneTitleText = displayName,
        sheetState = sheetState,
        subtitle = if (isHud) {
            stringResource(R.string.world_shared_media_hud_subtitle, ownerName, activeFaceIndex)
        } else {
            stringResource(R.string.world_shared_media_subtitle, ownerName, hit.distance, activeFaceIndex)
        },
        accentColor = cs.primary,
        onClose = {
            stopAllPlayback()
            onDismiss()
        },
        closeTestTag = "shared_media_close",
        scrollableBody = true,
        modifier = modifier.testTag("shared_media_sheet"),
    ) {
        // Multi-face selector when prim has media on more than one face
        if (mediaFaces.size > 1) {
            ThemedFlowActionRow(
                modifier = Modifier
                    .selectableGroup()
                    .testTag("shared_media_face_row"),
            ) {
                for ((faceIdx, _) in mediaFaces) {
                    ThemedChip(
                        selected = faceIdx == activeFaceIndex,
                        onClick = {
                            if (faceIdx != activeFaceIndex) {
                                stopAllPlayback()
                                activeFaceIndex = faceIdx
                            }
                        },
                        label = { Text(stringResource(R.string.world_shared_media_face_chip, faceIdx)) },
                        modifier = Modifier
                            .defaultMinSize(minHeight = 48.dp)
                            .testTag("shared_media_face_$faceIdx"),
                    )
                }
            }
        }

        SharedMediaAddressBar(
            canNavigate = canNavigate,
            activeUrl = activeUrl,
            urlInput = urlInput,
            onUrlInputChange = { urlInput = it },
            onReload = { performReloadOrRetry() },
            onNavigate = { navigateFromControls(it) },
            worldInput = host.worldInput,
        )

        // Status / Bounce-back banner (non-fatal errors, policy notices, and polite info)
        activeStatus?.takeUnless { it.isFatalCanvas }?.let { bannerStatus ->
            SharedMediaStatusBanner(
                status = bannerStatus,
                onRetry = { performReloadOrRetry() },
                onDismiss = { activeStatus = null },
            )
        }

        // 16:9 Media Canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(MaterialTheme.shapes.medium)
                .background(cs.surfaceContainerLowest)
                .border(1.dp, cs.outlineVariant, MaterialTheme.shapes.medium)
                .testTag("shared_media_canvas"),
            contentAlignment = Alignment.Center,
        ) {
            when {
                activeUrl.isBlank() -> {
                    Text(
                        text = stringResource(R.string.world_shared_media_no_url, activeFaceIndex),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                    )
                }

                probing -> {
                    LinkpointLoadingState(
                        layout = LinkpointLoadingLayout.Block,
                        size = 44.dp,
                        label = stringResource(R.string.world_shared_media_probing),
                    )
                }

                activeStatus?.isFatalCanvas == true -> {
                    val fatalStatus = activeStatus!!
                    SharedMediaRecoveryOverlay(
                        status = fatalStatus,
                        canOpenExternal = SharedMediaLogic.isHttpOrHttps(activeUrl),
                        onRetry = { performReloadOrRetry() },
                        onOpenExternal = { openExternalUrl() },
                    )
                }

                resolvedPlugin == MediaPlugin.WEB -> {
                    SharedMediaWebViewCanvas(
                        url = activeUrl,
                        isMuted = isMuted,
                        gridCacheKey = activeGridCacheKey,
                        generation = webViewGeneration,
                        webViewStorage = host.webViewStorage,
                        appLanguageTag = host.appLanguageTag.collectAsState().value,
                        audioFocusCoordinator = host.audioFocusCoordinator,
                        isPlaybackActive = isPlaying,
                        onPausedByLifecycleOrFocus = { isPlaying = false },
                        onWebViewReady = { wv ->
                            webViewRef = wv
                        },
                        onWebViewDisposed = { disposed -> if (webViewRef === disposed) webViewRef = null },
                        onPageTitleChanged = { title -> pageTitle = title },
                        onNavStateChanged = { back, fwd, current ->
                            webCanGoBack = back
                            webCanGoForward = fwd
                            if (current.isNotBlank() && current != "about:blank") {
                                urlInput = current
                            }
                        },
                        onInterceptNavigation = { candidateUrl ->
                            if (!SharedMediaLogic.isAllowedWebViewScheme(candidateUrl)) {
                                activeStatus = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_unsupported_scheme)
                                return@SharedMediaWebViewCanvas true
                            }
                            if (!SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl(candidateUrl)) {
                                activeStatus = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_non_public_address)
                                return@SharedMediaWebViewCanvas true
                            }
                            if (candidateUrl == lastBounceBackUrl) {
                                lastBounceBackUrl = null
                                return@SharedMediaWebViewCanvas false
                            }
                            if (targetId == null) return@SharedMediaWebViewCanvas false
                            when (val result = session.onMediaLocationChanged(targetId, activeFaceIndex, candidateUrl, isOwner, isGroupMember)) {
                                ViewerSession.MediaNavigateResult.Allowed -> {
                                    activeStatus = null
                                    activeUrl = candidateUrl
                                    urlInput = candidateUrl
                                    refreshImpl()
                                    false
                                }

                                is ViewerSession.MediaNavigateResult.BounceBack -> {
                                    handleBounceBack(result.url)
                                    true
                                }

                                ViewerSession.MediaNavigateResult.Failed -> {
                                    activeStatus = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_navigation_blocked)
                                    stopAllPlayback()
                                    refreshImpl()
                                    true
                                }
                            }
                        },
                        onError = { status ->
                            activeStatus = status
                        },
                    )
                }

                resolvedPlugin == MediaPlugin.VIDEO -> {
                    SharedMediaExoPlayerCanvas(
                        host = host,
                        url = activeUrl,
                        reloadNonce = reloadNonce,
                        autoLoop = activeEntry.autoLoop,
                        volume = targetVolume,
                        onPlayerReady = { exo -> exoPlayerRef = exo },
                        onPlayerDisposed = { disposed ->
                            if (exoPlayerRef === disposed) {
                                exoPlayerRef = null
                            }
                        },
                        onPlayingChanged = { playing -> isPlaying = playing },
                        onPausedByLifecycleOrFocus = { isPlaying = false },
                        onError = { status ->
                            activeStatus = status
                        },
                    )

                    // Bottom dark neutral overlayScrim + title & seek scrubber overlay
                    val videoOverlayColors = resolveSharedMediaVideoOverlayColors(lp)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .align(Alignment.BottomCenter)
                            .testTag("shared_media_video_overlay"),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(12.dp)
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            videoOverlayColors.featherTop,
                                            videoOverlayColors.scrimTop,
                                        ),
                                    ),
                                ),
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("shared_media_video_overlay_content")
                                .background(
                                    Brush.verticalGradient(
                                        colors = listOf(
                                            videoOverlayColors.scrimTop,
                                            videoOverlayColors.scrimBottom,
                                        ),
                                    ),
                                )
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = pageTitle?.takeIf { it.isNotBlank() } ?: displayName,
                                style = MaterialTheme.typography.titleSmall,
                                color = videoOverlayColors.titleColor,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.testTag("shared_media_video_title"),
                            )
                            val durationMs = exoDurationMs.coerceAtLeast(0L)
                            val displayFraction = if (isScrubbing) {
                                scrubPositionFraction
                            } else if (durationMs > 0L) {
                                (exoPositionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                            } else {
                                0f
                            }
                            val shownPosMs = if (isScrubbing && durationMs > 0L) {
                                (scrubPositionFraction * durationMs).toLong()
                            } else {
                                exoPositionMs
                            }
                            val scrubberLabel = stringResource(R.string.world_shared_media_scrubber_cd)
                            val scrubberState = stringResource(
                                R.string.world_shared_media_scrubber_state,
                                SharedMediaLogic.formatMediaTimestamp(shownPosMs),
                                SharedMediaLogic.formatMediaTimestamp(durationMs),
                            )
                            val performHaptic = rememberHapticPerformer()
                            val performUiAudio = rememberUiAudioPerformer()
                            val scrubberHapticTracker = remember {
                                SliderHapticTracker(initialValue = displayFraction, valueRange = 0f..1f, steps = 0)
                            }
                            SideEffect {
                                scrubberHapticTracker.sync(displayFraction, 0f..1f, 0)
                            }
                            SkinSlider(
                                value = displayFraction,
                                onValueChange = { frac ->
                                    if (scrubberHapticTracker.onUserValueChange(frac, 0f..1f, 0)) {
                                        performHaptic(HapticEffect.SLIDER_STEP)
                                        performUiAudio(UiInteractionSound.SLIDER_DETENT)
                                    }
                                    isScrubbing = true
                                    scrubPositionFraction = frac
                                },
                                onValueChangeFinished = {
                                    isScrubbing = false
                                    if (durationMs > 0L) {
                                        val targetMs = (scrubPositionFraction * durationMs).toLong()
                                        exoPlayerRef?.seekTo(targetMs)
                                        exoPositionMs = targetMs
                                        if (targetId != null) {
                                            session.seekObjectMedia(targetId, activeFaceIndex, targetMs / 1000f)
                                            refreshImpl()
                                        }
                                    }
                                },
                                enabled = durationMs > 0L && canControl,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("shared_media_scrubber")
                                    .semantics(
                                        mergeDescendants = true,
                                        properties = AccessibleControlsDefaults.buildSliderSemantics(
                                            label = scrubberLabel,
                                            formattedState = scrubberState,
                                        ),
                                    )
                                    .layout { measurable, constraints ->
                                        val placeable = measurable.measure(constraints)
                                        val minHeightPx = 48.dp.roundToPx()
                                        val finalHeight = maxOf(placeable.height, minHeightPx)
                                        layout(placeable.width, finalHeight) {
                                            placeable.placeRelative(0, (finalHeight - placeable.height) / 2)
                                        }
                                    }
                                    .defaultMinSize(minHeight = 48.dp)
                                    .minimumInteractiveComponentSize(),
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("shared_media_video_timestamps"),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = SharedMediaLogic.formatMediaTimestamp(shownPosMs),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = videoOverlayColors.timestampColor,
                                    modifier = Modifier.testTag("shared_media_video_position"),
                                )
                                Text(
                                    text = if (durationMs > 0L) {
                                        SharedMediaLogic.formatMediaTimestamp(durationMs)
                                    } else {
                                        stringResource(R.string.world_shared_media_live)
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = videoOverlayColors.timestampColor,
                                    modifier = Modifier.testTag("shared_media_video_duration"),
                                )
                            }
                        }
                    }
                }

                else -> {
                    Text(
                        text = activeStatus?.message?.resolve() ?: stringResource(R.string.world_shared_media_unsupported),
                        style = MaterialTheme.typography.bodyMedium,
                        color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }

        // Transport Control Row (reflows cleanly at 320dp/360dp with all >= 48 dp touch targets)
        ThemedFlowActionRow(
            modifier = Modifier.testTag("shared_media_transport_row"),
            horizontalSpacing = 8.dp,
            verticalSpacing = 8.dp,
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        ) {
            if (canNavigate) {
                TransportCircleButton(
                    icon = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.world_map_back),
                    enabled = resolvedPlugin == MediaPlugin.WEB && webCanGoBack,
                    onClick = { webViewRef?.goBack() },
                    testTag = "shared_media_back",
                )
                TransportCircleButton(
                    icon = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = stringResource(R.string.world_shared_media_forward_cd),
                    enabled = resolvedPlugin == MediaPlugin.WEB && webCanGoForward,
                    onClick = { webViewRef?.goForward() },
                    testTag = "shared_media_forward",
                )
                TransportCircleButton(
                    icon = Icons.Filled.Home,
                    contentDescription = stringResource(R.string.automation_landmark_home_chip),
                    enabled = activeEntry.homeUrl.isNotBlank(),
                    onClick = { navigateFromControls(activeEntry.homeUrl) },
                    testTag = "shared_media_home",
                )
            }

            // Prominent Play/Pause Pill
            ThemedClickableSurface(
                onClick = {
                    if (!canControl) {
                        activeStatus = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_playback_denied)
                        return@ThemedClickableSurface
                    }
                    if (isPlaying) {
                        if (targetId != null) {
                            session.pauseObjectMedia(targetId, activeFaceIndex)
                            refreshImpl()
                        }
                        exoPlayerRef?.pause()
                        webViewRef?.onPause()
                        isPlaying = false
                    } else {
                        val wasFatal = activeStatus?.isFatalCanvas == true
                        activeStatus = null
                        if (wasFatal) {
                            performReloadOrRetry()
                            return@ThemedClickableSurface
                        }
                        if (targetId != null) {
                            session.playObjectMedia(targetId, activeFaceIndex)
                            refreshImpl()
                        }
                        if (resolvedPlugin == MediaPlugin.VIDEO) {
                            val exo = exoPlayerRef
                            if (exo == null) {
                                reloadNonce++
                            } else {
                                if (exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED) {
                                    exo.prepare()
                                }
                                exo.playWhenReady = true
                                exo.play()
                            }
                        } else if (resolvedPlugin == MediaPlugin.WEB) {
                            val wv = webViewRef
                            if (wv == null) {
                                webViewGeneration++
                                reloadNonce++
                            } else {
                                wv.onResume()
                                if ((wv.url.isNullOrBlank() || wv.url == "about:blank") &&
                                    SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl(activeUrl)
                                ) {
                                    wv.loadUrlWithAppLocale(activeUrl, host)
                                }
                            }
                        }
                        isPlaying = true
                    }
                },
                enabled = canControl && activeUrl.isNotBlank(),
                color = cs.primaryContainer,
                contentColor = cs.onPrimaryContainer,
                shape = LocalLinkpointLook.current.buttonShape,
                modifier = Modifier
                    .defaultMinSize(minWidth = 72.dp, minHeight = 48.dp)
                    .testTag("shared_media_play_pause"),
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                        contentDescription = stringResource(if (isPlaying) R.string.media_action_pause else R.string.media_action_play),
                    )
                }
            }

            TransportCircleButton(
                icon = Icons.Filled.Stop,
                contentDescription = stringResource(R.string.world_sound_explorer_stop),
                enabled = canControl && activeUrl.isNotBlank(),
                onClick = { stopAllPlayback() },
                testTag = "shared_media_stop",
            )

            TransportCircleButton(
                icon = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                contentDescription = stringResource(if (isMuted) R.string.voice_action_unmute else R.string.voice_action_mute),
                stateDescription = AccessibleControlsDefaults.masterAudioMuteStateDescription(
                    isMuted,
                    stringResource(R.string.shell_master_audio_mute_state_muted),
                    stringResource(R.string.shell_master_audio_mute_state_unmuted),
                ),
                enabled = true,
                onClick = { isMuted = !isMuted },
                testTag = "shared_media_mute",
            )
        }

        // Bottom Action Strip (all >= 48 dp touch targets, matching Stitch mockup)
        ThemedFlowActionRow(
            modifier = Modifier.testTag("shared_media_action_strip"),
        ) {
            val touchReach = remember(isHud, rlvaEnabled, rlvaRestrictions, quantizedAgentPos, obj.localId, hit.worldPoint) {
                if (isHud) {
                    ViewerSession.RlvaTouchReach(allowed = true, exemptAsHudOrSelfAttachment = true)
                } else {
                    session.queryRlvaTouchReach(
                        localId = obj.localId,
                        position = hit.worldPoint,
                        rlvaEnabled = rlvaEnabled,
                    )
                }
            }
            val touchBlockedByRlva = touchReach.blockedByRlva
            val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)

            ThemedChip(
                selected = null,
                onClick = {
                    if (touchBlockedByRlva) {
                        activeStatus = SharedMediaRecovery.touchBlockedNotice(
                            touchReach.maxDistanceMeters,
                        )
                    } else if (runConnectedSessionAction(
                            session = session,
                            disconnectedMessage = disconnectedMsg,
                            onDisconnected = {
                                activeStatus = SharedMediaRecovery.policyNotice(
                                    R.string.shell_reconnecting_action_unavailable,
                                )
                            },
                        ) {
                            val _ = session.touchObject(obj.localId, activeFaceIndex, hit.worldPoint, hit.uv, hit.st, hit.normal, hit.binormal)
                        }
                    ) {
                        activeStatus = SharedMediaRecovery.politeInfo(
                            R.string.world_shared_media_status_touched_face,
                            activeFaceIndex,
                        )
                    }
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.TouchApp,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                label = {
                    Text(
                        text = props?.touchName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.world_area_search_action_touch),
                        maxLines = 1,
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("shared_media_action_touch"),
            )
            ThemedChip(
                selected = showDetails,
                onClick = { showDetails = !showDetails },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Info,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                },
                label = {
                    Text(
                        text = stringResource(R.string.world_shared_media_action_details),
                        maxLines = 1,
                    )
                },
                modifier = Modifier
                    .defaultMinSize(minHeight = 48.dp)
                    .testTag("shared_media_action_details"),
            )
            if (!isHud) {
                ThemedChip(
                    selected = null,
                    onClick = { onFocusCamera(hit.worldPoint) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.CenterFocusStrong,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    label = {
                        Text(
                            text = stringResource(R.string.world_shared_media_action_focus),
                            maxLines = 1,
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("shared_media_action_focus"),
                )
            }
            if (SharedMediaLogic.isHttpOrHttps(activeUrl)) {
                ThemedChip(
                    selected = null,
                    onClick = { openExternalUrl() },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    label = {
                        Text(
                            text = stringResource(R.string.world_shared_media_action_open_external),
                            maxLines = 1,
                        )
                    },
                    modifier = Modifier
                        .defaultMinSize(minHeight = 48.dp)
                        .testTag("shared_media_action_open_external"),
                )
            }
        }

        if (showDetails) {
            HorizontalDivider(color = cs.outlineVariant.copy(alpha = 0.5f))
            ThemedSectionTitle(stringResource(R.string.world_shared_media_details_heading))
            ObjectDetailsSummary(
                hit = hit,
                props = props,
                ownerName = ownerName,
                creatorName = creatorName,
                mediaFace = SharedMediaLogic.ResolvedMediaFace(
                    faceIndex = activeFaceIndex,
                    entry = activeEntry,
                    isPickedFace = activeFaceIndex == hit.faceIndex,
                ),
                mediaImpl = implState,
            )
        }
    }
}

@Composable
private fun SharedMediaAddressBar(
    canNavigate: Boolean,
    activeUrl: String,
    urlInput: String,
    onUrlInputChange: (String) -> Unit,
    onReload: () -> Unit,
    onNavigate: (String) -> Unit,
    worldInput: WorldInputController,
) {
    val cs = MaterialTheme.colorScheme
    // Address Row
    val isHttps = activeUrl.startsWith("https://", ignoreCase = true)
    val urlLabel = stringResource(R.string.world_shared_media_url_label)
    if (canNavigate) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("shared_media_address_bar"),
        ) {
            ThemedTextField(
                value = urlInput,
                onValueChange = onUrlInputChange,
                singleLine = true,
                label = { Text(urlLabel) },
                placeholder = { Text(stringResource(R.string.world_shared_media_url_placeholder)) },
                leadingIcon = {
                    Icon(
                        imageVector = if (isHttps) Icons.Filled.Lock else Icons.Filled.Public,
                        contentDescription = if (isHttps) "HTTPS" else "URL",
                        tint = cs.primary,
                        modifier = Modifier.size(18.dp),
                    )
                },
                trailingIcon = {
                    ThemedIconButton(
                        onClick = onReload,
                        enabled = activeUrl.isNotBlank(),
                        modifier = Modifier
                            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("shared_media_reload"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Refresh,
                            contentDescription = stringResource(R.string.world_shared_media_reload_cd),
                            tint = cs.onSurfaceVariant,
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(
                    onGo = { onNavigate(urlInput) },
                    onDone = { onNavigate(urlInput) },
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .worldTextInputFocus(worldInput)
                    .testTag("shared_media_url_input"),
            )
        }
    } else {
        val displayUrl = SharedMediaLogic.formatDisplayUrl(activeUrl)
        Surface(
            color = cs.surfaceContainerHigh,
            shape = MaterialTheme.shapes.small,
            border = BorderStroke(1.dp, cs.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .testTag("shared_media_address_bar"),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (isHttps) Icons.Filled.Lock else Icons.Filled.Public,
                    contentDescription = if (isHttps) "HTTPS" else "URL",
                    tint = cs.primary,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = displayUrl,
                    style = MaterialTheme.typography.bodyMedium,
                    color = cs.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 12.dp)
                        .semantics {
                            contentDescription = "$urlLabel: $displayUrl"
                        }
                        .testTag("shared_media_url_readonly"),
                )
                ThemedIconButton(
                    onClick = onReload,
                    enabled = activeUrl.isNotBlank(),
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("shared_media_reload"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = stringResource(R.string.world_shared_media_reload_cd),
                        tint = cs.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun TransportCircleButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit,
    testTag: String,
    stateDescription: String? = null,
) {
    val cs = MaterialTheme.colorScheme
    ThemedClickableSurface(
        onClick = onClick,
        enabled = enabled,
        shape = LocalLinkpointLook.current.buttonShape,
        color = if (enabled) cs.surfaceContainerHigh else cs.surfaceContainer,
        contentColor = if (enabled) cs.onSurface else cs.onSurfaceVariant.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, cs.outlineVariant.copy(alpha = if (enabled) 1f else 0.4f)),
        modifier = Modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
            .then(
                if (stateDescription != null) {
                    Modifier.semantics {
                        this.stateDescription = stateDescription
                    }
                } else {
                    Modifier
                },
            )
            .testTag(testTag),
    ) {
        Box(
            modifier = Modifier.size(48.dp),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

@Composable
internal fun SharedMediaStatusBanner(
    status: SharedMediaStatus,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    val isError = status.isError
    val containerColor = if (isError) cs.errorContainer else cs.secondaryContainer
    val contentColor = if (isError) cs.onErrorContainer else cs.onSecondaryContainer
    val liveRegionModifier = if (isError) {
        Modifier.linkpointAssertiveAlert()
    } else {
        Modifier.linkpointPoliteStatus()
    }
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = MaterialTheme.shapes.small,
        modifier = modifier
            .fillMaxWidth()
            .then(liveRegionModifier)
            .testTag("shared_media_status_banner"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = status.message.resolve(),
                style = MaterialTheme.typography.labelMedium,
                color = contentColor,
                modifier = Modifier
                    .weight(1f)
                    .padding(vertical = 8.dp),
            )
            if (status.isRetryable) {
                ThemedButton(
                    onClick = onRetry,
                    variant = ThemedButtonVariant.TEXT,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("shared_media_banner_retry"),
                ) {
                    Text(
                        text = stringResource(R.string.world_shared_media_action_retry),
                        color = contentColor,
                    )
                }
            }
            ThemedIconButton(
                onClick = onDismiss,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("shared_media_banner_dismiss"),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.world_shared_media_dismiss_banner_cd),
                    tint = contentColor,
                )
            }
        }
    }
}

@Composable
internal fun SharedMediaRecoveryOverlay(
    status: SharedMediaStatus,
    canOpenExternal: Boolean,
    onRetry: () -> Unit,
    onOpenExternal: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val cs = MaterialTheme.colorScheme
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(cs.surfaceContainerLow)
            .padding(12.dp)
            .linkpointAssertiveAlert()
            .testTag("shared_media_recovery_overlay"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Warning,
                contentDescription = null,
                tint = cs.error,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = (status.title ?: SharedMediaMessage(R.string.world_shared_media_recovery_video_title)).resolve(),
                style = MaterialTheme.typography.titleSmall,
                color = cs.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Text(
            text = status.message.resolve(),
            style = MaterialTheme.typography.bodySmall,
            color = cs.onSurfaceVariant,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ThemedButton(
                onClick = onRetry,
                variant = ThemedButtonVariant.PRIMARY,
                modifier = Modifier
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag("shared_media_recovery_retry"),
            ) {
                Text(stringResource(R.string.world_shared_media_action_retry))
            }
            if (canOpenExternal) {
                ThemedButton(
                    onClick = onOpenExternal,
                    variant = ThemedButtonVariant.OUTLINED,
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("shared_media_recovery_open_external"),
                ) {
                    Text(stringResource(R.string.world_shared_media_action_open_external))
                }
            }
        }
    }
}

internal class SharedMediaWebViewClient(
    private val dns: Dns = SharedMediaWebViewGuard.defaultPublicOnlyDns,
    private val isMutedProvider: () -> Boolean = { false },
    private val onNavStateChanged: (canGoBack: Boolean, canGoForward: Boolean, currentUrl: String) -> Unit = { _, _, _ -> },
    private val onInterceptNavigation: (String) -> Boolean = { false },
    private val onError: (SharedMediaStatus) -> Unit = {},
    private val onRenderProcessGoneCallback: (WebView?) -> Unit = {},
) : WebViewClient() {

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        val req = request ?: return false
        val candidate = req.url?.toString() ?: return false
        if (!SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl(candidate)) {
            if (req.isForMainFrame) {
                onError(
                    if (!SharedMediaLogic.isAllowedWebViewScheme(candidate)) {
                        SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_unsupported_scheme)
                    } else {
                        SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_non_public_address)
                    },
                )
            }
            return true
        }
        if (!req.isForMainFrame) return false
        return onInterceptNavigation(candidate)
    }

    override fun shouldInterceptRequest(
        view: WebView?,
        request: WebResourceRequest?,
    ): WebResourceResponse? {
        val url = request?.url?.toString()
        if (!SharedMediaWebViewGuard.isAllowedInterceptRequestUrl(url, dns)) {
            return SharedMediaWebViewGuard.blockedWebResourceResponse()
        }
        return null
    }

    override fun onPageFinished(view: WebView?, finishedUrl: String?) {
        val wv = view ?: return
        applySharedMediaWebViewMute(wv, isMutedProvider())
        onNavStateChanged(wv.canGoBack(), wv.canGoForward(), finishedUrl.orEmpty())
    }

    override fun onReceivedError(
        view: WebView?,
        request: WebResourceRequest?,
        error: WebResourceError?,
    ) {
        if (request?.isForMainFrame == true) {
            onError(SharedMediaRecovery.pageLoadError())
        }
    }

    override fun onRenderProcessGone(
        view: WebView?,
        detail: RenderProcessGoneDetail?,
    ): Boolean {
        onRenderProcessGoneCallback(view)
        onError(SharedMediaRecovery.webViewCrash())
        return true
    }
}

private fun WebView.loadUrlWithAppLocale(url: String, host: ViewerHost) {
    val headers = WebViewLocaleGuard.acceptLanguageHeaders(
        context = context,
        explicitLanguageTag = host.appLanguageTag.value.takeIf { it.isNotBlank() },
    )
    loadUrl(url, headers)
}

@Composable
internal fun SharedMediaWebViewCanvas(
    url: String,
    isMuted: Boolean,
    gridCacheKey: String,
    generation: Int,
    webViewStorage: GridWebViewStorageManager?,
    onWebViewReady: (WebView) -> Unit,
    onWebViewDisposed: (WebView) -> Unit = {},
    onPageTitleChanged: (String?) -> Unit,
    onNavStateChanged: (canGoBack: Boolean, canGoForward: Boolean, currentUrl: String) -> Unit,
    onInterceptNavigation: (String) -> Boolean,
    onError: (SharedMediaStatus) -> Unit,
    appLanguageTag: String = "",
    audioFocusCoordinator: AppAudioFocusCoordinator? = null,
    isPlaybackActive: Boolean = true,
    onPausedByLifecycleOrFocus: () -> Unit = {},
) {
    var createdWebView by remember(gridCacheKey, generation, appLanguageTag) { mutableStateOf<WebView?>(null) }
    val effectiveMuted = BindWebViewOverlayAudio(
        webView = createdWebView,
        isPlaybackActive = isPlaybackActive,
        isUserMuted = isMuted,
        audioFocusCoordinator = audioFocusCoordinator,
        onPausedByLifecycleOrFocus = onPausedByLifecycleOrFocus,
    )
    val latestMuted by rememberUpdatedState(effectiveMuted)
    val webViewCd = stringResource(R.string.world_shared_media_webview_cd)
    val surfaceColor = MaterialTheme.colorScheme.surface
    val isDark = !LocalLinkpoint.current.isLight

    DisposableEffect(gridCacheKey, generation, appLanguageTag) {
        onDispose {
            createdWebView?.let { wv ->
                wv.stopLoading()
                wv.onPause()
                wv.loadUrl("about:blank")
                wv.clearHistory()
                wv.removeAllViews()
                wv.destroy()
                webViewStorage?.detachWebView(wv, gridCacheKey)
                onWebViewDisposed(wv)
            }
            createdWebView = null
        }
    }

    key(gridCacheKey, generation, appLanguageTag) {
        AndroidView(
            factory = { context ->
                WebViewLocaleGuard.createWebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    contentDescription = webViewCd
                    val _ = webViewStorage?.attachWebView(this, gridCacheKey)
                    configureSharedMediaWebView(this)
                    applyThemedWebViewSurface(this, surfaceColor, isDark)
                    webChromeClient = object : WebChromeClient() {
                        override fun onReceivedTitle(view: WebView?, title: String?) {
                            onPageTitleChanged(title)
                        }
                    }
                    webViewClient = SharedMediaWebViewClient(
                        isMutedProvider = { latestMuted },
                        onNavStateChanged = onNavStateChanged,
                        onInterceptNavigation = onInterceptNavigation,
                        onError = onError,
                        onRenderProcessGoneCallback = { view ->
                            if (view != null) {
                                (view.parent as? ViewGroup)?.removeView(view)
                                val _ = runCatching { view.destroy() }
                                webViewStorage?.detachWebView(view, gridCacheKey)
                                onWebViewDisposed(view)
                            }
                            if (createdWebView === view) {
                                createdWebView = null
                            }
                        },
                    )
                    createdWebView = this
                    onWebViewReady(this)
                    if (url.isNotBlank() && SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl(url)) {
                        val headers = WebViewLocaleGuard.acceptLanguageHeaders(
                            context = context,
                            explicitLanguageTag = appLanguageTag.takeIf { it.isNotBlank() },
                        )
                        loadUrl(url, headers)
                    }
                }
            },
            update = { view ->
                if (view.contentDescription != webViewCd) {
                    view.contentDescription = webViewCd
                }
                applyThemedWebViewSurface(view, surfaceColor, isDark)
            },
            modifier = Modifier
                .fillMaxSize()
                .semantics {
                    contentDescription = webViewCd
                }
                .testTag("shared_media_webview"),
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
internal fun SharedMediaExoPlayerCanvas(
    host: ViewerHost,
    url: String,
    reloadNonce: Int,
    autoLoop: Boolean,
    volume: Float,
    onPlayerReady: (ExoPlayer) -> Unit,
    onPlayerDisposed: (ExoPlayer) -> Unit = {},
    onPlayingChanged: (Boolean) -> Unit,
    onError: (SharedMediaStatus) -> Unit,
    onPausedByLifecycleOrFocus: () -> Unit = {},
) {
    val ctx = LocalContext.current
    val videoCd = stringResource(R.string.world_shared_media_video_cd)
    val activeGridCacheKey by host.activeGridCacheKey.collectAsState()
    val streamingCacheGeneration by host.streamingCacheGeneration.collectAsState()
    val exo = remember(url, reloadNonce, activeGridCacheKey, streamingCacheGeneration) {
        val dsFactory = host.streamingCache.buildMediaDataSourceFactory(SharedMediaProber.USER_AGENT)
        host.mediaPlayerFactory.createPlayer(
            context = ctx,
            role = MediaPlayerRole.VIDEO_OVERLAY,
            dataSourceFactory = dsFactory,
        )
            .apply {
                this.volume = volume.coerceIn(0f, 1f)
                repeatMode = if (autoLoop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        onPlayingChanged(isPlaying)
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        onError(SharedMediaRecovery.classifyPlaybackException(error))
                    }
                })
                setMediaItem(MediaItem.fromUri(url.toUri()))
                playWhenReady = true
                prepare()
            }
    }

    BindExoPlayerOverlayAudio(
        player = exo,
        targetVolume = volume,
        audioFocusCoordinator = host.audioFocusCoordinator,
        onPausedByLifecycleOrFocus = onPausedByLifecycleOrFocus,
    )

    DisposableEffect(exo) {
        onPlayerReady(exo)
        onDispose {
            if (host.mediaPlayerFactory.unregisterIfActive(exo)) {
                val _ = runCatching { exo.stop() }
                val _ = runCatching { exo.clearMediaItems() }
                val _ = runCatching { exo.release() }
            }
            onPlayerDisposed(exo)
        }
    }

    AndroidView(
        factory = { context ->
            PlayerView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                contentDescription = videoCd
                player = exo
                useController = false
            }
        },
        update = { view ->
            if (view.player !== exo) {
                view.player = exo
            }
            if (view.contentDescription != videoCd) {
                view.contentDescription = videoCd
            }
        },
        modifier = Modifier
            .fillMaxSize()
            .semantics {
                contentDescription = videoCd
            }
            .testTag("shared_media_exoplayer"),
    )
}
