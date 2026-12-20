package app.linkpoint.viewer.ui

import android.webkit.WebView
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.audio.AppAudioFocusCoordinator
import app.linkpoint.viewer.audio.MediaFocusState
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Behavioral Robolectric Compose tests verifying that [ParcelVideoPlayerDialog],
 * [SharedMediaExoPlayerCanvas], and [SharedMediaWebViewCanvas] bind to [AppAudioFocusCoordinator]
 * and [LocalLifecycleOwner] `ON_PAUSE` through the shared overlay audio binder.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class, qualifiers = "w412dp-h915dp")
class OverlayMediaAudioLifecycleRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeLifecycleOwner(
        initialState: Lifecycle.State = Lifecycle.State.RESUMED,
    ) : LifecycleOwner {
        private val registry = LifecycleRegistry(this).apply {
            currentState = initialState
        }

        override val lifecycle: Lifecycle
            get() = registry

        fun handleLifecycleEvent(event: Lifecycle.Event) {
            registry.handleLifecycleEvent(event)
        }
    }

    @Test
    fun sharedMediaExoPlayerCanvasDucksRestoresPausesOnLifecycleAndReleasesLeaseOnDispose() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val coordinator = app.host.audioFocusCoordinator
        val lifecycleOwner = FakeLifecycleOwner(Lifecycle.State.RESUMED)
        var showCanvas by mutableStateOf(true)
        var capturedPlayer: ExoPlayer? = null
        var pausedCallbackCount = 0

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    if (showCanvas) {
                        SharedMediaExoPlayerCanvas(
                            host = app.host,
                            url = "https://example.com/video.mp4",
                            reloadNonce = 0,
                            autoLoop = false,
                            volume = 0.8f,
                            onPlayerReady = { capturedPlayer = it },
                            onPlayingChanged = {},
                            onError = {},
                            onPausedByLifecycleOrFocus = { pausedCallbackCount++ },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val exo = capturedPlayer
        assertNotNull(exo)
        assertTrue(coordinator.isOverlayMediaFocusActive)
        assertEquals(0.8f, exo!!.volume, 0.001f)

        // Higher-priority tone preview ducks overlay volume immediately.
        val toneOwner = Any()
        val _ = coordinator.requestTonePreviewFocus(toneOwner) {}
        composeRule.waitForIdle()
        assertEquals(MediaFocusState.DUCKED, coordinator.overlayMediaFocusState.value)
        assertEquals(0.8f * AppAudioFocusCoordinator.DUCK_VOLUME_MULTIPLIER, exo.volume, 0.001f)

        // Ending tone preview restores target volume.
        coordinator.abandonTonePreviewFocus(toneOwner)
        composeRule.waitForIdle()
        assertEquals(MediaFocusState.GAINED, coordinator.overlayMediaFocusState.value)
        assertEquals(0.8f, exo.volume, 0.001f)

        // Lifecycle ON_PAUSE pauses ExoPlayer and releases overlay focus lease without auto-resuming on ON_RESUME.
        composeRule.runOnUiThread {
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        composeRule.waitForIdle()
        assertFalse(exo.playWhenReady)
        assertFalse(coordinator.isOverlayMediaFocusActive)
        assertTrue(pausedCallbackCount >= 1)

        composeRule.runOnUiThread {
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertFalse("ON_RESUME must not auto-resume paused overlay", exo.playWhenReady)
        assertFalse(coordinator.isOverlayMediaFocusActive)

        // Explicit user resume re-acquires focus lease; leaving composition releases it cleanly.
        composeRule.runOnUiThread {
            exo.playWhenReady = true
        }
        composeRule.waitForIdle()
        assertTrue(coordinator.isOverlayMediaFocusActive)

        showCanvas = false
        composeRule.waitForIdle()
        assertFalse(coordinator.isOverlayMediaFocusActive)
    }

    @Test
    fun parcelVideoPlayerDialogReleasesLeaseOnPauseAndDisposal() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val coordinator = app.host.audioFocusCoordinator
        val lifecycleOwner = FakeLifecycleOwner(Lifecycle.State.RESUMED)
        var showDialog by mutableStateOf(true)

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    if (showDialog) {
                        ParcelVideoPlayerDialog(
                            host = app.host,
                            url = "https://example.com/parcel-video.mp4",
                            volume = 0.75f,
                            onDismiss = { showDialog = false },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertTrue(coordinator.isOverlayMediaFocusActive)

        // Mic capture pauses overlay and releases lease.
        val micOwner = Any()
        val _ = coordinator.requestMicCaptureFocus(micOwner) {}
        composeRule.waitForIdle()
        assertFalse(coordinator.isOverlayMediaFocusActive)
        coordinator.abandonMicCaptureFocus(micOwner)

        // Leaving composition ensures no leaked overlay lease.
        showDialog = false
        composeRule.waitForIdle()
        assertFalse(coordinator.isOverlayMediaFocusActive)
    }

    @Test
    fun sharedMediaWebViewCanvasPausesAndReleasesLeaseOnLifecyclePauseAndDisposal() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val coordinator = app.host.audioFocusCoordinator
        val lifecycleOwner = FakeLifecycleOwner(Lifecycle.State.RESUMED)
        var showCanvas by mutableStateOf(true)
        var isPlaybackActive by mutableStateOf(true)
        var capturedWebView: WebView? = null
        var pausedCallbacks = 0

        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    if (showCanvas) {
                        SharedMediaWebViewCanvas(
                            url = "about:blank",
                            isMuted = false,
                            gridCacheKey = "test-grid",
                            generation = 0,
                            webViewStorage = null,
                            audioFocusCoordinator = coordinator,
                            isPlaybackActive = isPlaybackActive,
                            onPausedByLifecycleOrFocus = {
                                pausedCallbacks++
                                isPlaybackActive = false
                            },
                            onWebViewReady = { capturedWebView = it },
                            onPageTitleChanged = {},
                            onNavStateChanged = { _, _, _ -> },
                            onInterceptNavigation = { false },
                            onError = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertNotNull(capturedWebView)
        assertTrue(coordinator.isOverlayMediaFocusActive)

        // Lifecycle ON_PAUSE pauses WebView and releases overlay focus lease.
        composeRule.runOnUiThread {
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        }
        composeRule.waitForIdle()
        assertFalse(isPlaybackActive)
        assertFalse(coordinator.isOverlayMediaFocusActive)
        assertTrue(pausedCallbacks >= 1)

        // ON_RESUME must not auto-resume playback.
        composeRule.runOnUiThread {
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertFalse(isPlaybackActive)
        assertFalse(coordinator.isOverlayMediaFocusActive)

        // Explicit resume re-acquires lease; leaving composition releases it.
        isPlaybackActive = true
        composeRule.waitForIdle()
        assertTrue(coordinator.isOverlayMediaFocusActive)

        showCanvas = false
        composeRule.waitForIdle()
        assertFalse(coordinator.isOverlayMediaFocusActive)
    }
}
