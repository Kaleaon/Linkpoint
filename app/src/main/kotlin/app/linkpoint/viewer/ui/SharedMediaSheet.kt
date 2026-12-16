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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.audio.StreamUrlResolver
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
import app.linkpoint.viewer.data.GridWebViewStorageManager
import app.linkpoint.viewer.media.MediaPlayerRole
import app.linkpoint.viewer.net.ParcelMediaHttpGuard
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
import app.linkpoint.viewer.ui.components.ThemedChip
import app.linkpoint.viewer.ui.components.ThemedClickableSurface
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedIconButton
import app.linkpoint.viewer.ui.components.ThemedSectionTitle
import app.linkpoint.viewer.ui.components.ThemedTextField
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import app.linkpoint.viewer.ui.components.UiInteractionSound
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

    /**
     * Evaluates whether a Quick-Touch tap on [pickedFaceIndex] should open the Shared Media sheet
     * directly via [ObjectMediaPlayback.firstClickShouldInteract]. Only applies when the tapped
     * face itself carries a [MediaEntry].
     */
    fun shouldOpenSharedMediaOnFirstClick(
        obj: SimObject,
        pickedFaceIndex: Int,
        mediaImpl: MediaImplState?,
        settingAllows: Boolean = true,
    ): ResolvedMediaFace? {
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
    var statusMessage by remember(targetId, activeFaceIndex) { mutableStateOf<String?>(null) }
    var isErrorStatus by remember(targetId, activeFaceIndex) { mutableStateOf(false) }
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
    var lastBounceBackUrl by remember(targetId, activeFaceIndex) { mutableStateOf<String?>(null) }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var exoPlayerRef by remember { mutableStateOf<ExoPlayer?>(null) }

    fun refreshImpl() {
        implState = targetId?.let { session.mediaImplFor(it, activeFaceIndex) }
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
            isErrorStatus = true
            statusMessage = "Blocked non-public media address"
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
        if (probe.plugin == MediaPlugin.WEB) {
            webViewRef?.loadUrl(activeUrl)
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

    // Apply volume / mute changes to ExoPlayer and WebView.
    val targetVolume = if (isMuted) 0f else audioSettings.effectiveMediaVolume.coerceIn(0f, 1f)
    LaunchedEffect(exoPlayerRef, targetVolume) {
        exoPlayerRef?.volume = targetVolume
    }
    LaunchedEffect(webViewRef, isMuted) {
        webViewRef?.let { wv ->
            applySharedMediaWebViewMute(wv, isMuted)
        }
    }

    fun handleBounceBack(bounceUrl: String) {
        if (!SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl(bounceUrl)) {
            lastBounceBackUrl = null
            resolvedPlugin = MediaPlugin.UNKNOWN
            isErrorStatus = true
            statusMessage = "Blocked non-public media address"
            stopAllPlayback()
            refreshImpl()
            return
        }
        if (SharedMediaLogic.isAboutBlank(bounceUrl)) {
            lastBounceBackUrl = bounceUrl
            isErrorStatus = true
            statusMessage = "Navigation blocked by prim whitelist — returned to allowed page"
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
                isErrorStatus = true
                statusMessage = "Blocked non-public media address"
                stopAllPlayback()
                refreshImpl()
            } else {
                lastBounceBackUrl = bounceUrl
                isErrorStatus = true
                statusMessage = "Navigation blocked by prim whitelist — returned to allowed page"
                activeUrl = bounceUrl
                urlInput = bounceUrl
                webViewRef?.loadUrl(bounceUrl)
                refreshImpl()
            }
        }
    }

    fun navigateFromControls(rawCandidate: String) {
        if (!canNavigate) {
            isErrorStatus = true
            statusMessage = "Navigation disabled by prim media permissions"
            return
        }
        val normalized = SharedMediaLogic.normalizeUserUrl(rawCandidate)
        if (normalized.isEmpty()) return
        focusManager.clearFocus()
        if (!SharedMediaLogic.isAllowedWebViewScheme(normalized)) {
            isErrorStatus = true
            statusMessage = "Blocked unsupported URL scheme"
            return
        }
        if (!SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl(normalized)) {
            isErrorStatus = true
            statusMessage = "Blocked non-public media address"
            return
        }
        if (targetId != null) {
            when (val res = session.onMediaLocationChanged(targetId, activeFaceIndex, normalized, isOwner, isGroupMember)) {
                ViewerSession.MediaNavigateResult.Allowed -> {
                    lastBounceBackUrl = null
                    isErrorStatus = false
                    statusMessage = null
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
                    isErrorStatus = true
                    statusMessage = "Navigation blocked by media permissions or whitelist"
                    stopAllPlayback()
                    refreshImpl()
                }
            }
        } else {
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
        sheetState = sheetState,
        modifier = modifier.testTag("shared_media_sheet"),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 8.dp)
                .padding(bottom = 16.dp),
        ) {
            ThemedToolPanel(
                title = displayName,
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
                embeddedInSheet = true,
                modifier = Modifier.fillMaxWidth(),
            ) {
                // Multi-face selector when prim has media on more than one face
                if (mediaFaces.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .selectableGroup()
                            .testTag("shared_media_face_row"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                            onValueChange = { urlInput = it },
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
                                    onClick = {
                                        if (resolvedPlugin == MediaPlugin.WEB) {
                                            webViewRef?.reload()
                                        } else {
                                            reloadNonce++
                                        }
                                        if (targetId != null) {
                                            session.playObjectMedia(targetId, activeFaceIndex)
                                            refreshImpl()
                                        }
                                        isPlaying = true
                                    },
                                    modifier = Modifier
                                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag("shared_media_reload"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Refresh,
                                        contentDescription = "Reload",
                                        tint = cs.onSurfaceVariant,
                                    )
                                }
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Go,
                            ),
                            keyboardActions = KeyboardActions(
                                onGo = { navigateFromControls(urlInput) },
                                onDone = { navigateFromControls(urlInput) },
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .worldTextInputFocus(host.worldInput)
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
                                .padding(horizontal = 12.dp),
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
                        }
                    }
                }

                // Status / Bounce-back banner
                statusMessage?.let { msg ->
                    val liveRegionModifier = if (isErrorStatus) {
                        Modifier.linkpointAssertiveAlert()
                    } else {
                        Modifier.linkpointPoliteStatus()
                    }
                    Surface(
                        color = if (isErrorStatus) cs.errorContainer else cs.secondaryContainer,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(liveRegionModifier)
                            .testTag("shared_media_status_banner"),
                    ) {
                        Text(
                            text = msg,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (isErrorStatus) cs.onErrorContainer else cs.onSecondaryContainer,
                            modifier = Modifier
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                        )
                    }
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

                        resolvedPlugin == MediaPlugin.WEB -> {
                            SharedMediaWebViewCanvas(
                                url = activeUrl,
                                isMuted = isMuted,
                                gridCacheKey = activeGridCacheKey,
                                webViewStorage = host.webViewStorage,
                                onWebViewReady = { wv ->
                                    webViewRef = wv
                                    applySharedMediaWebViewMute(wv, isMuted)
                                },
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
                                        isErrorStatus = true
                                        statusMessage = "Blocked unsupported URL scheme"
                                        return@SharedMediaWebViewCanvas true
                                    }
                                    if (!SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl(candidateUrl)) {
                                        isErrorStatus = true
                                        statusMessage = "Blocked non-public media address"
                                        return@SharedMediaWebViewCanvas true
                                    }
                                    if (candidateUrl == lastBounceBackUrl) {
                                        lastBounceBackUrl = null
                                        return@SharedMediaWebViewCanvas false
                                    }
                                    if (targetId == null) return@SharedMediaWebViewCanvas false
                                    when (val result = session.onMediaLocationChanged(targetId, activeFaceIndex, candidateUrl, isOwner, isGroupMember)) {
                                        ViewerSession.MediaNavigateResult.Allowed -> {
                                            isErrorStatus = false
                                            statusMessage = null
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
                                            isErrorStatus = true
                                            statusMessage = "Navigation blocked by media permissions or whitelist"
                                            stopAllPlayback()
                                            refreshImpl()
                                            true
                                        }
                                    }
                                },
                                onError = { errMsg ->
                                    isErrorStatus = true
                                    statusMessage = errMsg
                                },
                            )
                        }

                        resolvedPlugin == MediaPlugin.VIDEO -> {
                            SharedMediaExoPlayerCanvas(
                                host = host,
                                url = activeUrl,
                                autoLoop = activeEntry.autoLoop,
                                volume = targetVolume,
                                onPlayerReady = { exo -> exoPlayerRef = exo },
                                onPlayingChanged = { playing -> isPlaying = playing },
                                onError = { errMsg ->
                                    isErrorStatus = true
                                    statusMessage = errMsg
                                },
                            )

                            // Bottom gradient scrim + title & seek scrubber overlay (matches Stitch mockup)
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .align(Alignment.BottomCenter)
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                cs.surfaceContainerLowest.copy(alpha = 0f),
                                                cs.surfaceContainerLowest.copy(alpha = 0.92f),
                                            ),
                                        ),
                                    )
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = pageTitle?.takeIf { it.isNotBlank() } ?: displayName,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = cs.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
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
                                            .height(28.dp)
                                            .semantics(
                                                properties = AccessibleControlsDefaults.buildSliderSemantics(
                                                    label = scrubberLabel,
                                                    formattedState = scrubberState,
                                                ),
                                            )
                                            .testTag("shared_media_scrubber"),
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = SharedMediaLogic.formatMediaTimestamp(shownPosMs),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                        )
                                        Text(
                                            text = if (durationMs > 0L) {
                                                SharedMediaLogic.formatMediaTimestamp(durationMs)
                                            } else {
                                                stringResource(R.string.world_shared_media_live)
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = cs.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }

                        else -> {
                            Text(
                                text = statusMessage ?: stringResource(R.string.world_shared_media_unsupported),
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
                            contentDescription = "Back",
                            enabled = resolvedPlugin == MediaPlugin.WEB && webCanGoBack,
                            onClick = { webViewRef?.goBack() },
                            testTag = "shared_media_back",
                        )
                        TransportCircleButton(
                            icon = Icons.AutoMirrored.Filled.ArrowForward,
                            contentDescription = "Forward",
                            enabled = resolvedPlugin == MediaPlugin.WEB && webCanGoForward,
                            onClick = { webViewRef?.goForward() },
                            testTag = "shared_media_forward",
                        )
                        TransportCircleButton(
                            icon = Icons.Filled.Home,
                            contentDescription = "Home",
                            enabled = activeEntry.homeUrl.isNotBlank(),
                            onClick = { navigateFromControls(activeEntry.homeUrl) },
                            testTag = "shared_media_home",
                        )
                    }

                    // Prominent Play/Pause Pill
                    ThemedClickableSurface(
                        onClick = {
                            if (!canControl) {
                                isErrorStatus = true
                                statusMessage = "Playback control denied by prim permissions"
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
                                if (targetId != null) {
                                    session.playObjectMedia(targetId, activeFaceIndex)
                                    refreshImpl()
                                }
                                if (resolvedPlugin == MediaPlugin.VIDEO) {
                                    exoPlayerRef?.let { exo ->
                                        if (exo.playbackState == Player.STATE_IDLE || exo.playbackState == Player.STATE_ENDED) {
                                            exo.prepare()
                                        }
                                        exo.playWhenReady = true
                                        exo.play()
                                    }
                                } else if (resolvedPlugin == MediaPlugin.WEB) {
                                    webViewRef?.onResume()
                                    if ((webViewRef?.url.isNullOrBlank() || webViewRef?.url == "about:blank") &&
                                        SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl(activeUrl)
                                    ) {
                                        webViewRef?.loadUrl(activeUrl)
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
                                contentDescription = if (isPlaying) "Pause" else "Play",
                            )
                        }
                    }

                    TransportCircleButton(
                        icon = Icons.Filled.Stop,
                        contentDescription = "Stop",
                        enabled = canControl && activeUrl.isNotBlank(),
                        onClick = { stopAllPlayback() },
                        testTag = "shared_media_stop",
                    )

                    TransportCircleButton(
                        icon = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                        contentDescription = if (isMuted) "Unmute" else "Mute",
                        stateDescription = AccessibleControlsDefaults.masterAudioMuteStateDescription(isMuted),
                        enabled = true,
                        onClick = { isMuted = !isMuted },
                        testTag = "shared_media_mute",
                    )
                }

                // Bottom Action Strip (all >= 48 dp touch targets, matching Stitch mockup)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .testTag("shared_media_action_strip"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val maxTouchDist = remember(rlvaEnabled, rlvaRestrictions) {
                        if (rlvaEnabled) session.rlva.maxTouchDistanceMeters() else null
                    }
                    val touchBlockedByRlva = !isHud && maxTouchDist != null && hit.distance > maxTouchDist
                    val disconnectedMsg = stringResource(R.string.shell_reconnecting_action_unavailable)

                    ThemedChip(
                        selected = null,
                        onClick = {
                            if (touchBlockedByRlva) {
                                isErrorStatus = true
                                statusMessage = "Touch blocked by RLVa (max %.1f m)".format(maxTouchDist)
                            } else if (runConnectedSessionAction(
                                    session = session,
                                    disconnectedMessage = disconnectedMsg,
                                    onDisconnected = {
                                        isErrorStatus = true
                                        statusMessage = it
                                    },
                                ) {
                                    val _ = session.touchObject(obj.localId, activeFaceIndex, hit.worldPoint, hit.uv, hit.st, hit.normal, hit.binormal)
                                }
                            ) {
                                isErrorStatus = false
                                statusMessage = "Touched face $activeFaceIndex"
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
                                text = props?.touchName?.takeIf { it.isNotBlank() } ?: "Touch",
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
                            onClick = {
                                scope.launch {
                                    runCatching {
                                        val intent = Intent(Intent.ACTION_VIEW, activeUrl.toUri()).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        }
                                        ctx.startActivity(intent)
                                    }.onFailure {
                                        isErrorStatus = true
                                        statusMessage = "No browser available to open URL"
                                    }
                                }
                            },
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

internal class SharedMediaWebViewClient(
    private val dns: Dns = SharedMediaWebViewGuard.defaultPublicOnlyDns,
    private val isMutedProvider: () -> Boolean = { false },
    private val onNavStateChanged: (canGoBack: Boolean, canGoForward: Boolean, currentUrl: String) -> Unit = { _, _, _ -> },
    private val onInterceptNavigation: (String) -> Boolean = { false },
    private val onError: (String) -> Unit = {},
    private val onRenderProcessGoneCallback: (WebView?) -> Unit = {},
) : WebViewClient() {

    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
        val req = request ?: return false
        val candidate = req.url?.toString() ?: return false
        if (!SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl(candidate)) {
            if (req.isForMainFrame) {
                onError(
                    if (!SharedMediaLogic.isAllowedWebViewScheme(candidate)) {
                        "Blocked unsupported URL scheme"
                    } else {
                        "Blocked non-public media address"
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
            onError("Page failed to load: ${error?.description ?: "network error"}")
        }
    }

    override fun onRenderProcessGone(
        view: WebView?,
        detail: RenderProcessGoneDetail?,
    ): Boolean {
        onRenderProcessGoneCallback(view)
        onError("Web renderer closed — reload to recover")
        return true
    }
}

@Composable
private fun SharedMediaWebViewCanvas(
    url: String,
    isMuted: Boolean,
    gridCacheKey: String,
    webViewStorage: GridWebViewStorageManager?,
    onWebViewReady: (WebView) -> Unit,
    onPageTitleChanged: (String?) -> Unit,
    onNavStateChanged: (canGoBack: Boolean, canGoForward: Boolean, currentUrl: String) -> Unit,
    onInterceptNavigation: (String) -> Boolean,
    onError: (String) -> Unit,
) {
    var createdWebView by remember(gridCacheKey) { mutableStateOf<WebView?>(null) }
    val latestMuted by rememberUpdatedState(isMuted)
    val webViewCd = stringResource(R.string.world_shared_media_webview_cd)

    DisposableEffect(gridCacheKey) {
        onDispose {
            createdWebView?.let { wv ->
                wv.stopLoading()
                wv.onPause()
                wv.loadUrl("about:blank")
                wv.clearHistory()
                wv.removeAllViews()
                wv.destroy()
                webViewStorage?.detachWebView(wv, gridCacheKey)
            }
            createdWebView = null
        }
    }

    key(gridCacheKey) {
        AndroidView(
            factory = { context ->
                WebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    contentDescription = webViewCd
                    val _ = webViewStorage?.attachWebView(this, gridCacheKey)
                    configureSharedMediaWebView(this)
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
                            }
                            if (createdWebView === view) {
                                createdWebView = null
                            }
                        },
                    )
                    createdWebView = this
                    onWebViewReady(this)
                    if (url.isNotBlank() && SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl(url)) {
                        loadUrl(url)
                    }
                }
            },
            update = { view ->
                if (view.contentDescription != webViewCd) {
                    view.contentDescription = webViewCd
                }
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
private fun SharedMediaExoPlayerCanvas(
    host: ViewerHost,
    url: String,
    autoLoop: Boolean,
    volume: Float,
    onPlayerReady: (ExoPlayer) -> Unit,
    onPlayingChanged: (Boolean) -> Unit,
    onError: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val videoCd = stringResource(R.string.world_shared_media_video_cd)
    val exo = remember(url) {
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
                        var cur: Throwable? = error
                        var code: Int? = null
                        while (cur != null) {
                            if (cur is HttpDataSource.InvalidResponseCodeException) {
                                code = cur.responseCode
                                break
                            }
                            cur = cur.cause
                        }
                        onError(
                            if (code != null) {
                                "Media stream unavailable (HTTP $code)"
                            } else {
                                "Media playback error: ${error.errorCodeName}"
                            },
                        )
                    }
                })
                setMediaItem(MediaItem.fromUri(url.toUri()))
                playWhenReady = true
                prepare()
            }
    }

    DisposableEffect(exo) {
        onPlayerReady(exo)
        onDispose {
            host.mediaPlayerFactory.unregister(exo)
            exo.stop()
            exo.release()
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
