package app.linkpoint.viewer.ui

import android.webkit.WebView
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.audio.MediaFocusState
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Shared Compose lifecycle and audio-focus binder for foreground media overlays (`ExoPlayer`
 * dialogs/canvases and `SharedMediaWebViewCanvas`).
 *
 * - Acquires a reference-counted [AppAudioFocusCoordinator.OverlayMediaFocusLease] while
 *   [isPlaybackActive] is `true` and releases it on pause, stop, `ON_PAUSE`, or disposal.
 * - Observes [LocalLifecycleOwner] `ON_PAUSE` events and pauses playback immediately without
 *   auto-resuming on `ON_RESUME`.
 * - Observes [AppAudioFocusCoordinator.overlayMediaFocusState] and forwards focus transitions to
 *   [onFocusStateChanged].
 */
@Composable
internal fun BindOverlayMediaAudioLifecycle(
    audioFocusCoordinator: AppAudioFocusCoordinator?,
    isPlaybackActive: Boolean,
    onPausePlayback: () -> Unit,
    onFocusStateChanged: (MediaFocusState) -> Unit,
) {
    var activeLease by remember(audioFocusCoordinator) {
        mutableStateOf<AppAudioFocusCoordinator.OverlayMediaFocusLease?>(null)
    }
    val latestOnPausePlayback by rememberUpdatedState(onPausePlayback)
    val latestOnFocusStateChanged by rememberUpdatedState(onFocusStateChanged)

    fun releaseLease() {
        val lease = activeLease ?: return
        activeLease = null
        audioFocusCoordinator?.releaseOverlayMediaLease(lease)
    }

    DisposableEffect(audioFocusCoordinator, isPlaybackActive) {
        if (audioFocusCoordinator != null && isPlaybackActive) {
            if (activeLease == null) {
                activeLease = audioFocusCoordinator.acquireOverlayMediaLease()
            }
        } else {
            releaseLease()
        }
        onDispose {
            releaseLease()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, audioFocusCoordinator) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                releaseLease()
                latestOnPausePlayback()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            releaseLease()
        }
    }

    val focusStateFlow = remember(audioFocusCoordinator) {
        audioFocusCoordinator?.overlayMediaFocusState ?: MutableStateFlow(MediaFocusState.GAINED)
    }
    val focusState by focusStateFlow.collectAsState()

    LaunchedEffect(focusState, isPlaybackActive) {
        if (isPlaybackActive) {
            latestOnFocusStateChanged(focusState)
        }
    }
}

/**
 * Binds an [ExoPlayer] video overlay to [AppAudioFocusCoordinator] and [LocalLifecycleOwner]
 * `ON_PAUSE` handling.
 *
 * - Scales [ExoPlayer.setVolume] by [AppAudioFocusCoordinator.DUCK_VOLUME_MULTIPLIER] on
 *   [MediaFocusState.DUCKED] and restores [targetVolume] on [MediaFocusState.GAINED].
 * - Pauses playback and releases the overlay focus lease on [MediaFocusState.PAUSED], `ON_PAUSE`,
 *   noisy-output disconnect, explicit pause/stop, or disposal.
 */
@OptIn(UnstableApi::class)
@Composable
internal fun BindExoPlayerOverlayAudio(
    player: ExoPlayer,
    targetVolume: Float,
    audioFocusCoordinator: AppAudioFocusCoordinator?,
    onPausedByLifecycleOrFocus: () -> Unit = {},
) {
    var wantsPlayback by remember(player) {
        mutableStateOf(player.playWhenReady || player.isPlaying)
    }
    val latestTargetVolume by rememberUpdatedState(targetVolume.coerceIn(0f, 1f))
    val latestOnPaused by rememberUpdatedState(onPausedByLifecycleOrFocus)

    val focusStateFlow = remember(audioFocusCoordinator) {
        audioFocusCoordinator?.overlayMediaFocusState ?: MutableStateFlow(MediaFocusState.GAINED)
    }
    val focusState by focusStateFlow.collectAsState()

    DisposableEffect(player, audioFocusCoordinator) {
        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(
                playWhenReady: Boolean,
                reason: Int,
            ) {
                if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY) {
                    wantsPlayback = false
                    audioFocusCoordinator?.onOverlayMediaAudioBecomingNoisy()
                    latestOnPaused()
                } else {
                    wantsPlayback = playWhenReady
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if ((playbackState == Player.STATE_ENDED || playbackState == Player.STATE_IDLE) && !player.playWhenReady) {
                    wantsPlayback = false
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
        }
    }

    BindOverlayMediaAudioLifecycle(
        audioFocusCoordinator = audioFocusCoordinator,
        isPlaybackActive = wantsPlayback,
        onPausePlayback = {
            wantsPlayback = false
            val _ = runCatching { player.pause() }
            latestOnPaused()
        },
        onFocusStateChanged = { state ->
            when (state) {
                MediaFocusState.GAINED -> {
                    val _ = runCatching { player.volume = latestTargetVolume }
                }

                MediaFocusState.DUCKED -> {
                    val _ = runCatching {
                        player.volume = latestTargetVolume * AppAudioFocusCoordinator.DUCK_VOLUME_MULTIPLIER
                    }
                }

                MediaFocusState.PAUSED -> {
                    wantsPlayback = false
                    val _ = runCatching { player.pause() }
                    latestOnPaused()
                }
            }
        },
    )

    LaunchedEffect(player, targetVolume, focusState) {
        val clamped = targetVolume.coerceIn(0f, 1f)
        val effectiveVolume = if (focusState == MediaFocusState.DUCKED) {
            clamped * AppAudioFocusCoordinator.DUCK_VOLUME_MULTIPLIER
        } else {
            clamped
        }
        val _ = runCatching { player.volume = effectiveVolume }
    }
}

/**
 * Binds a shared-media [WebView] overlay to [AppAudioFocusCoordinator] and [LocalLifecycleOwner]
 * `ON_PAUSE` handling.
 *
 * Returns whether the [WebView] should currently be muted (combining [isUserMuted] with
 * non-[MediaFocusState.GAINED] coordinator states).
 */
@Composable
internal fun BindWebViewOverlayAudio(
    webView: WebView?,
    isPlaybackActive: Boolean,
    isUserMuted: Boolean,
    audioFocusCoordinator: AppAudioFocusCoordinator?,
    onPausedByLifecycleOrFocus: () -> Unit = {},
    onApplyMute: (WebView, Boolean) -> Unit = { wv, muted -> applySharedMediaWebViewMute(wv, muted) },
): Boolean {
    val latestWebView by rememberUpdatedState(webView)
    val latestIsUserMuted by rememberUpdatedState(isUserMuted)
    val latestOnPaused by rememberUpdatedState(onPausedByLifecycleOrFocus)
    val latestOnApplyMute by rememberUpdatedState(onApplyMute)

    val focusStateFlow = remember(audioFocusCoordinator) {
        audioFocusCoordinator?.overlayMediaFocusState ?: MutableStateFlow(MediaFocusState.GAINED)
    }
    val focusState by focusStateFlow.collectAsState()
    val effectiveMuted = isUserMuted || focusState != MediaFocusState.GAINED

    BindOverlayMediaAudioLifecycle(
        audioFocusCoordinator = audioFocusCoordinator,
        isPlaybackActive = webView != null && isPlaybackActive,
        onPausePlayback = {
            latestWebView?.let { wv ->
                val _ = runCatching { wv.onPause() }
            }
            latestOnPaused()
        },
        onFocusStateChanged = { state ->
            val wv = latestWebView ?: return@BindOverlayMediaAudioLifecycle
            when (state) {
                MediaFocusState.GAINED -> latestOnApplyMute(wv, latestIsUserMuted)

                MediaFocusState.DUCKED -> latestOnApplyMute(wv, true)

                MediaFocusState.PAUSED -> {
                    latestOnApplyMute(wv, true)
                    val _ = runCatching { wv.onPause() }
                    latestOnPaused()
                }
            }
        },
    )

    LaunchedEffect(webView, effectiveMuted) {
        val wv = webView ?: return@LaunchedEffect
        latestOnApplyMute(wv, effectiveMuted)
    }

    return effectiveMuted
}
