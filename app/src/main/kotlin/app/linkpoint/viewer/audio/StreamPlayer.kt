package app.linkpoint.viewer.audio

import android.content.Context
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.extractor.metadata.icy.IcyHeaders
import androidx.media3.extractor.metadata.icy.IcyInfo
import app.linkpoint.core.audio.ResolvedStream
import app.linkpoint.core.audio.StreamUrlResolver
import app.linkpoint.viewer.data.StreamingCacheController
import app.linkpoint.viewer.media.MediaPlayerFactory
import app.linkpoint.viewer.media.MediaPlayerRole
import app.linkpoint.viewer.net.BlockedMediaTargetException
import app.linkpoint.viewer.net.ParcelMediaHttpGuard
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.net.URI
import java.net.UnknownHostException
import java.net.UnknownServiceException

enum class StreamStatus { IDLE, PREPARING, PLAYING, PAUSED, ERROR }

data class StreamMeta(
    val nowPlaying: String? = null,
    val station: String? = null,
    val resolvedUrl: String? = null,
    val bitrateKbps: Int? = null,
)

/**
 * Metadata to carry into opening [url] as the current candidate.
 *
 * A different candidate URL is a different endpoint (fallback mirror or a
 * reconnect that fell back to the primary), so the previous endpoint's
 * track, station, and bitrate must not keep showing until — or unless —
 * the new endpoint sends its own ICY metadata. The first candidate keeps
 * the probe-discovered station because [StreamMeta.resolvedUrl] already
 * names it. Reopening the same endpoint after an error keeps the station
 * and bitrate but drops the track, which may have changed during the
 * outage.
 */
internal fun StreamMeta.forCandidate(url: String, reopening: Boolean): StreamMeta = when {
    url != resolvedUrl -> StreamMeta(resolvedUrl = url)
    reopening -> copy(nowPlaying = null)
    else -> this
}

/**
 * Applies one ICY `StreamTitle` update. An empty title is an explicit
 * "nothing playing" from the station (track ended, DJ talk break), so it
 * clears [StreamMeta.nowPlaying] instead of leaving the last track up.
 */
internal fun StreamMeta.withIcyTitle(rawTitle: String?): StreamMeta = copy(nowPlaying = rawTitle?.trim()?.takeIf { it.isNotEmpty() })

/**
 * Production Jetpack Media3 / ExoPlayer internet audio stream engine for Second Life parcel music
 * and parcel audio media.
 *
 * Handles:
 *  - SHOUTcast v1/v2 & Icecast live radio (MP3, AAC/AAC+, Ogg Vorbis, Opus)
 *  - `.pls`, `.m3u`, and `.xspf` playlist unpacking via [StreamUrlResolver]
 *  - HLS (`.m3u8`) adaptive streams via [HlsMediaSource]
 *  - HTTP <-> HTTPS cross-protocol redirects (via OkHttp)
 *  - Live ICY metadata (`IcyInfo` / `IcyHeaders`: Now Playing track, station name, bitrate)
 *  - Android AudioFocus & headphone-unplug (`setHandleAudioBecomingNoisy`)
 *  - Automatic fallback URL cycling & live-stream reconnect backoff
 */
@OptIn(UnstableApi::class)
internal class StreamPlayer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mediaPlayerFactory: MediaPlayerFactory,
    private val isPrimaryAudio: Boolean = false,
    private val cacheController: StreamingCacheController? = null,
    private val onPlayerChanged: (ExoPlayer?) -> Unit = {},
    private val onAudioBecomingNoisy: () -> Unit = {},
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main,
    private val onChange: (StreamStatus, String?, StreamMeta) -> Unit,
) {
    private var player: ExoPlayer? = null

    val activePlayer: ExoPlayer?
        get() = player
    private var requestedUrl: String? = null
    private var candidates: List<String> = emptyList()
    private var candidateIndex = 0
    private var isHlsStream = false
    private var wantPlaying = false
    private var wantLoop = false
    private var currentVolume = 0.6f

    val canReconnect: Boolean
        get() = requestedUrl != null && wantPlaying

    internal val volume: Float
        get() = currentVolume
    private var status = StreamStatus.IDLE
    private var meta = StreamMeta()
    private var resolveJob: Job? = null
    private var reconnectJob: Job? = null
    private var reconnectAttempt = 0
    private var pendingSeekMs: Long? = null

    internal val okHttp: OkHttpClient = cacheController?.directOkHttpClient
        ?: ParcelMediaHttpGuard.newMediaOkHttpClientBuilder().build()

    private fun currentDataSourceFactory() = cacheController?.buildMediaDataSourceFactory(USER_AGENT)
        ?: OkHttpDataSource.Factory(okHttp)
            .setUserAgent(USER_AGENT)
            .setDefaultRequestProperties(mapOf("Icy-MetaData" to "1"))

    fun update(url: String?, play: Boolean, loop: Boolean, volume: Float) {
        val cleanUrl = url?.trim()?.takeIf { it.isNotEmpty() }
        wantPlaying = play
        wantLoop = loop
        currentVolume = volume.coerceIn(0f, 1f)

        if (cleanUrl != requestedUrl) {
            stopInternal(clearUrl = true)
            requestedUrl = cleanUrl
            if (cleanUrl != null && play) {
                startResolution(cleanUrl)
            } else if (cleanUrl != null) {
                emit(StreamStatus.PAUSED, null, StreamMeta())
            }
            return
        }

        val p = player
        if (p != null) {
            p.volume = currentVolume
            p.repeatMode = if (loop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
            p.playWhenReady = play
            if (!play && status == StreamStatus.PLAYING) {
                emit(StreamStatus.PAUSED, null, meta)
            }
        } else if (cleanUrl != null && play && resolveJob?.isActive != true) {
            startResolution(cleanUrl)
        }
    }

    fun setVolume(volume: Float) {
        currentVolume = volume.coerceIn(0f, 1f)
        player?.volume = currentVolume
    }

    /** Force-reconnect the currently active stream (useful after network handoff or DJ switch). */
    fun reconnect() {
        val url = requestedUrl ?: return
        if (!wantPlaying) return
        stopInternal(clearUrl = false)
        startResolution(url)
    }

    fun seekTo(ms: Int) {
        val target = ms.coerceAtLeast(0).toLong()
        val p = player
        if (p != null && p.playbackState != Player.STATE_IDLE) {
            p.seekTo(target)
        } else {
            pendingSeekMs = target
        }
    }

    /**
     * Releases the active [ExoPlayer] instance so the streaming cache can be safely reconfigured
     * without clearing [requestedUrl], [wantPlaying], [wantLoop], or [currentVolume].
     */
    fun releaseForCacheReset() {
        stopInternal(clearUrl = false)
        emit(StreamStatus.IDLE, null, meta)
    }

    fun release() {
        stopInternal(clearUrl = true)
    }

    private fun stopInternal(clearUrl: Boolean) {
        resolveJob?.cancel()
        resolveJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        reconnectAttempt = 0
        pendingSeekMs = null
        val previousPlayer = player
        player = null
        if (previousPlayer != null) {
            onPlayerChanged(null)
            mediaPlayerFactory.unregister(previousPlayer)
            val _ = runCatching { previousPlayer.stop() }
            val _ = runCatching { previousPlayer.release() }
        }
        candidates = emptyList()
        candidateIndex = 0
        meta = StreamMeta()
        if (clearUrl) {
            requestedUrl = null
            emit(StreamStatus.IDLE, null, meta)
        }
    }

    private fun startResolution(rawUrl: String) {
        if (!StreamUrlResolver.isPlayableHttpUrl(rawUrl)) {
            emit(StreamStatus.ERROR, "Unsupported stream URL (must be http:// or https://)", StreamMeta())
            return
        }
        emit(StreamStatus.PREPARING, "Resolving stream…", StreamMeta())
        resolveJob?.cancel()
        resolveJob = scope.launch(ioDispatcher) {
            val resolved = resolvePlaylistIfNeeded(rawUrl)
            val allUrls = buildList {
                add(resolved.streamUrl)
                addAll(resolved.fallbackUrls)
            }.distinct()
            val probe = probePlayableCandidates(allUrls, resolved.isHls, resolved.playlistTitle)
            withContext(mainDispatcher) {
                if (requestedUrl != rawUrl) return@withContext
                when (probe) {
                    is ProbeOutcome.Playable -> {
                        candidates = probe.remainingUrls
                        candidateIndex = 0
                        isHlsStream = probe.isHls
                        meta = StreamMeta(
                            station = probe.title ?: resolved.playlistTitle,
                            resolvedUrl = probe.remainingUrls.firstOrNull(),
                        )
                        openCurrentCandidate()
                    }

                    is ProbeOutcome.Failed -> {
                        candidates = emptyList()
                        candidateIndex = 0
                        emit(StreamStatus.ERROR, probe.message, StreamMeta(resolvedUrl = rawUrl))
                    }
                }
            }
        }
    }

    private sealed class ProbeOutcome {
        data class Playable(
            val remainingUrls: List<String>,
            val isHls: Boolean,
            val title: String?,
        ) : ProbeOutcome()

        data class Failed(val message: String) : ProbeOutcome()
    }

    /**
     * Probe stream candidates via OkHttp before handing a URL to ExoPlayer so dead endpoints
     * (HTTP 404/410/403), HTML status pages on SHOUTcast root paths, or disguised playlist URLs
     * are handled cleanly without spamming `ExoPlayerImplInternal` `InvalidResponseCodeException`s.
     */
    private fun probePlayableCandidates(
        initialUrls: List<String>,
        initialIsHls: Boolean,
        initialTitle: String?,
    ): ProbeOutcome {
        val queue = ArrayDeque(initialUrls)
        val visited = HashSet<String>()
        var lastHttpFailure: Int? = null
        var sawBlockedTarget = false
        var sawCleartextBlocked = false
        var discoveredTitle = initialTitle

        while (queue.isNotEmpty()) {
            val url = queue.removeFirst()
            if (!visited.add(url)) continue
            if (!StreamUrlResolver.isPlayableHttpUrl(url)) {
                sawBlockedTarget = true
                Log.w(TAG, "Blocked non-public stream candidate: $url")
                continue
            }

            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Icy-MetaData", "1")
                .build()

            val outcome = runCatching {
                okHttp.newCall(req).execute().use { resp ->
                    val code = resp.code
                    val finalUrl = resp.request.url.toString()
                    val ct = resp.header("Content-Type")
                    val icyName = resp.header("icy-name")?.trim()?.takeIf { it.isNotEmpty() }
                    if (icyName != null && discoveredTitle == null) {
                        discoveredTitle = icyName
                    }

                    if (!resp.isSuccessful) {
                        lastHttpFailure = code
                        Log.w(TAG, "Stream preflight HTTP $code for $url")
                        null
                    } else if (StreamUrlResolver.looksLikePlaylistUrl(finalUrl) ||
                        StreamUrlResolver.looksLikePlaylistContentType(ct)
                    ) {
                        val body = readBoundedPlaylistText(resp.body)
                        val parsed = StreamUrlResolver.parsePlaylistBody(body, finalUrl, ct)
                        if (parsed != null) {
                            if (parsed.isHls) {
                                ProbeOutcome.Playable(
                                    remainingUrls = listOf(parsed.streamUrl) + parsed.fallbackUrls,
                                    isHls = true,
                                    title = parsed.playlistTitle ?: discoveredTitle,
                                )
                            } else {
                                if (parsed.playlistTitle != null && discoveredTitle == null) {
                                    discoveredTitle = parsed.playlistTitle
                                }
                                // Queue extracted entries at the front of the queue to probe them next.
                                val entries = listOf(parsed.streamUrl) + parsed.fallbackUrls
                                for (entry in entries.asReversed()) {
                                    if (entry !in visited) queue.addFirst(entry)
                                }
                                null
                            }
                        } else {
                            ProbeOutcome.Playable(
                                remainingUrls = listOf(finalUrl) + queue.toList(),
                                isHls = initialIsHls || StreamUrlResolver.isHlsUrl(finalUrl),
                                title = discoveredTitle,
                            )
                        }
                    } else if (StreamUrlResolver.isHtmlContentType(ct) && queue.isNotEmpty()) {
                        // Bare SHOUTcast v1 `/` often returns an HTML status page; skip to `/;` fallback.
                        null
                    } else {
                        ProbeOutcome.Playable(
                            remainingUrls = listOf(finalUrl) + queue.toList(),
                            isHls = initialIsHls || StreamUrlResolver.isHlsUrl(finalUrl),
                            title = discoveredTitle,
                        )
                    }
                }
            }.getOrElse { e ->
                Log.w(TAG, "Stream preflight error for $url: ${e.message}")
                val blocked = e is BlockedMediaTargetException ||
                    (e is UnknownHostException && e.message?.startsWith("Blocked non-public media") == true)
                when {
                    blocked -> {
                        sawBlockedTarget = true
                        null
                    }

                    isCleartextBlocked(e) -> {
                        sawCleartextBlocked = true
                        val httpsCandidate = upgradeToHttpsIfHttp(url)
                        if (httpsCandidate != null && httpsCandidate !in visited) {
                            queue.addFirst(httpsCandidate)
                        }
                        null
                    }

                    queue.isEmpty() && lastHttpFailure == null && !sawBlockedTarget && !sawCleartextBlocked -> {
                        // Transient IO errors may still succeed via ExoPlayer or next candidate.
                        ProbeOutcome.Playable(listOf(url), initialIsHls || StreamUrlResolver.isHlsUrl(url), discoveredTitle)
                    }

                    else -> null
                }
            }

            if (outcome != null) return outcome
        }

        val errMsg = when (val code = lastHttpFailure) {
            404, 410 -> "Stream offline (HTTP $code)"

            401, 403 -> "Stream access denied (HTTP $code)"

            null -> when {
                sawBlockedTarget -> "Blocked non-public stream URL"
                sawCleartextBlocked -> "Stream blocked by network security policy"
                else -> "No playable stream URL found"
            }

            else -> "Stream unavailable (HTTP $code)"
        }
        return ProbeOutcome.Failed(errMsg)
    }

    private fun resolvePlaylistIfNeeded(rawUrl: String): ResolvedStream {
        // HLS manifests are handled directly by Media3 HlsMediaSource.
        if (StreamUrlResolver.isHlsUrl(rawUrl) && !rawUrl.lowercase().contains("listen")) {
            return ResolvedStream(streamUrl = rawUrl, isHls = true)
        }
        // Only pre-fetch body if the URL looks like a playlist (.pls / .m3u / .xspf) so we don't stall live audio streams.
        if (StreamUrlResolver.looksLikePlaylistUrl(rawUrl)) {
            val playlistCandidates = listOfNotNull(rawUrl, upgradeToHttpsIfHttp(rawUrl)).distinct()
            for (playlistUrl in playlistCandidates) {
                var cleartextRejected = false
                val bodyAndType = runCatching {
                    val req = Request.Builder()
                        .url(playlistUrl)
                        .header("User-Agent", USER_AGENT)
                        .build()
                    val playlistHttp = cacheController?.cachingOkHttpClient ?: okHttp
                    playlistHttp.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val ct = resp.header("Content-Type")
                        val text = readBoundedPlaylistText(resp.body)
                        text to ct
                    }
                }.onFailure { err ->
                    cleartextRejected = isCleartextBlocked(err)
                }.getOrNull()
                if (bodyAndType != null) {
                    val parsed = StreamUrlResolver.parsePlaylistBody(bodyAndType.first, playlistUrl, bodyAndType.second)
                    if (parsed != null) return parsed
                }
                if (!cleartextRejected) break
            }
        }
        return StreamUrlResolver.buildCandidates(rawUrl)
    }

    private fun openCurrentCandidate() {
        val url = candidates.getOrNull(candidateIndex) ?: run {
            emit(StreamStatus.ERROR, "No playable stream URL found", meta)
            return
        }
        val previousPlayer = player
        meta = meta.forCandidate(url, reopening = previousPlayer != null)
        emit(StreamStatus.PREPARING, null, meta)

        player = null
        if (previousPlayer != null) {
            onPlayerChanged(null)
            mediaPlayerFactory.unregister(previousPlayer)
            val _ = runCatching { previousPlayer.release() }
        }
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val dsFactory = currentDataSourceFactory()
        val exo = mediaPlayerFactory.createPlayer(
            context = context,
            role = MediaPlayerRole.AUDIO_STREAM,
            dataSourceFactory = dsFactory,
            isPrimaryAudio = isPrimaryAudio,
        ) { builder ->
            val _ = builder
                .setAudioAttributes(audioAttrs, false) // AudioFocus coordinated by AppAudioFocusCoordinator
                .setHandleAudioBecomingNoisy(true) // pause when headphones unplug
        }

        exo.volume = currentVolume
        exo.repeatMode = if (wantLoop) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> emit(StreamStatus.PREPARING, null, meta)

                    Player.STATE_READY -> {
                        reconnectAttempt = 0
                        pendingSeekMs?.let { pos ->
                            pendingSeekMs = null
                            exo.seekTo(pos)
                        }
                        emit(if (exo.playWhenReady) StreamStatus.PLAYING else StreamStatus.PAUSED, null, meta)
                    }

                    Player.STATE_ENDED -> {
                        if (!wantLoop) emit(StreamStatus.PAUSED, null, meta)
                    }

                    Player.STATE_IDLE -> Unit
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                    wantPlaying = false
                    reconnectJob?.cancel()
                    reconnectJob = null
                    emit(StreamStatus.PAUSED, null, meta)
                    onAudioBecomingNoisy()
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) {
                    reconnectAttempt = 0
                    emit(StreamStatus.PLAYING, null, meta)
                } else if (exo.playbackState == Player.STATE_READY) {
                    emit(StreamStatus.PAUSED, null, meta)
                }
            }

            override fun onMetadata(metadata: Metadata) {
                var next = meta
                for (i in 0 until metadata.length()) {
                    when (val entry = metadata.get(i)) {
                        is IcyInfo -> next = next.withIcyTitle(entry.title)

                        is IcyHeaders -> {
                            val name = entry.name?.trim()?.takeIf { it.isNotEmpty() }
                            val kbps = if (entry.bitrate > 0) entry.bitrate / 1000 else null
                            next = next.copy(
                                station = name ?: next.station,
                                bitrateKbps = kbps ?: next.bitrateKbps,
                            )
                        }
                    }
                }
                if (next != meta) {
                    meta = next
                    emit(status, null, meta)
                }
            }

            override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
                val title = mediaMetadata.title?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                val station = mediaMetadata.station?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                val next = meta.copy(
                    nowPlaying = title ?: meta.nowPlaying,
                    station = station ?: meta.station,
                )
                if (next != meta) {
                    meta = next
                    emit(status, null, meta)
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val httpCode = findHttpResponseCode(error)
                Log.w(TAG, "Media3 stream error (${error.errorCodeName}, http=$httpCode) for $url: ${error.message}")
                // 1. Try next fallback URL (e.g. SHOUTcast `/;` or backup playlist mirror).
                if (candidateIndex + 1 < candidates.size) {
                    candidateIndex++
                    openCurrentCandidate()
                    return
                }
                // 2. Never retry permanent policy or HTTP errors (cleartext blocked, 404/410/403).
                if (isCleartextBlocked(error)) {
                    emit(StreamStatus.ERROR, "Stream blocked by network security policy", meta)
                    return
                }
                if (httpCode != null && StreamUrlResolver.isPermanentHttpFailure(httpCode)) {
                    emit(StreamStatus.ERROR, "Stream offline (HTTP $httpCode)", meta)
                    return
                }
                // 3. Retry transient network drops with exponential backoff.
                if (wantPlaying && reconnectAttempt < MAX_RECONNECT_ATTEMPTS) {
                    reconnectAttempt++
                    val backoffMs = 1_500L * reconnectAttempt
                    emit(StreamStatus.PREPARING, "Reconnecting ($reconnectAttempt/$MAX_RECONNECT_ATTEMPTS)…", meta)
                    reconnectJob?.cancel()
                    reconnectJob = scope.launch(mainDispatcher) {
                        delay(backoffMs)
                        if (wantPlaying && requestedUrl != null) {
                            candidateIndex = 0
                            openCurrentCandidate()
                        }
                    }
                    return
                }
                val detail = if (httpCode != null) "HTTP $httpCode" else error.errorCodeName
                emit(StreamStatus.ERROR, "Stream error: $detail", meta)
            }
        })

        val mediaItem = MediaItem.fromUri(url.toUri())
        if (isHlsStream || StreamUrlResolver.isHlsUrl(url)) {
            val hlsSource = HlsMediaSource.Factory(dsFactory).createMediaSource(mediaItem)
            exo.setMediaSource(hlsSource)
        } else {
            exo.setMediaItem(mediaItem)
        }
        exo.playWhenReady = wantPlaying
        exo.prepare()
        player = exo
        onPlayerChanged(exo)
    }

    private fun findHttpResponseCode(error: Throwable?): Int? {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 10) {
            if (cur is HttpDataSource.InvalidResponseCodeException) {
                return cur.responseCode
            }
            cur = cur.cause
            depth++
        }
        return null
    }

    private fun isCleartextBlocked(error: Throwable?): Boolean {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 10) {
            if (cur is UnknownServiceException) {
                val msg = cur.message.orEmpty()
                if (msg.contains("CLEARTEXT", ignoreCase = true) ||
                    msg.contains("network security policy", ignoreCase = true)
                ) {
                    return true
                }
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun upgradeToHttpsIfHttp(url: String): String? = runCatching {
        val uri = URI(url.trim())
        if (!uri.scheme.equals("http", ignoreCase = true)) return@runCatching null
        val port = if (uri.port == 80) -1 else uri.port
        val upgraded = URI(
            "https",
            uri.userInfo,
            uri.host,
            port,
            uri.path,
            uri.query,
            uri.fragment,
        ).toString()
        if (StreamUrlResolver.isPlayableHttpUrl(upgraded)) upgraded else null
    }.getOrNull()

    private fun readBoundedPlaylistText(body: ResponseBody, maxBytes: Long = MAX_PLAYLIST_BYTES): String {
        val src = body.source()
        src.request(maxBytes)
        return src.buffer.clone().readUtf8(minOf(src.buffer.size, maxBytes))
    }

    private fun emit(s: StreamStatus, message: String?, m: StreamMeta) {
        status = s
        onChange(s, message, m)
    }

    private companion object {
        const val TAG = "StreamPlayer"
        const val USER_AGENT = "Linkpoint-Android/2.0 (SecondLife; ExoPlayer/Media3)"
        const val MAX_RECONNECT_ATTEMPTS = 3
        const val MAX_PLAYLIST_BYTES = 64L * 1024L
    }
}
