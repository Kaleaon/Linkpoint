package app.linkpoint.viewer.ui

import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class VideoOverlayCacheResetComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun sharedMediaExoPlayerCanvasRecreatesPlayerOnGenerationAndGridKeyChangeWithoutCrashAfterPreRelease() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val readyPlayers = ArrayList<ExoPlayer>()

        composeRule.setContent {
            MaterialTheme {
                SharedMediaExoPlayerCanvas(
                    host = host,
                    url = "https://media.example.invalid/stream.mp4",
                    reloadNonce = 0,
                    autoLoop = false,
                    volume = 0.5f,
                    onPlayerReady = { val _ = readyPlayers.add(it) },
                    onPlayingChanged = {},
                    onError = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, readyPlayers.size)
        assertEquals(1, host.activeExoPlayerRegistry.activeCount())
        val firstPlayer = readyPlayers[0]

        // Simulate cache-reset teardown releasing VIDEO_OVERLAY players BEFORE Compose disposes oldExo,
        // then incrementing streamingCacheGeneration.
        composeRule.runOnUiThread {
            host.activeExoPlayerRegistry.releaseVideoOverlaysForCacheReset()
        }
        assertEquals(0, host.activeExoPlayerRegistry.activeCount())

        val resetDone = CompletableDeferred<Unit>()
        val _ = CoroutineScope(Dispatchers.IO).launch {
            host.withGridCacheLock {
                host.withStreamingCacheResetLocked(resetStreamingCache = true) {}
            }
            resetDone.complete(Unit)
        }
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            resetDone.isCompleted && readyPlayers.size >= 2
        }
        composeRule.waitForIdle()

        assertEquals(2, readyPlayers.size)
        val secondPlayer = readyPlayers[1]
        assertNotSame("Incrementing streamingCacheGeneration must recreate ExoPlayer", firstPlayer, secondPlayer)
        assertEquals(1, host.activeExoPlayerRegistry.activeCount())

        // Changing activeGridCacheKey while url stays identical must also recreate ExoPlayer cleanly.
        val nextKey = if (host.activeGridCacheKey.value == "osgrid") "agni" else "osgrid"
        composeRule.runOnUiThread {
            host.activeExoPlayerRegistry.releaseVideoOverlaysForCacheReset()
            host.activeGridCacheKey.value = nextKey
        }
        composeRule.waitForIdle()

        assertEquals(3, readyPlayers.size)
        val thirdPlayer = readyPlayers[2]
        assertNotSame("Changing activeGridCacheKey must recreate ExoPlayer", secondPlayer, thirdPlayer)
        assertEquals(1, host.activeExoPlayerRegistry.activeCount())
    }

    @Test
    fun parcelVideoPlayerDialogRecreatesPlayerOnGenerationAndGridKeyChangeWithoutCrashAfterPreRelease() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host

        composeRule.setContent {
            MaterialTheme {
                ParcelVideoPlayerDialog(
                    host = host,
                    url = "https://media.example.invalid/parcel.mp4",
                    volume = 0.7f,
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, host.activeExoPlayerRegistry.activeCount())

        // Pre-release the overlay player as SimpleCache reset does, then bump streamingCacheGeneration.
        composeRule.runOnUiThread {
            host.activeExoPlayerRegistry.releaseVideoOverlaysForCacheReset()
        }
        assertEquals(0, host.activeExoPlayerRegistry.activeCount())

        val resetDone = CompletableDeferred<Unit>()
        val _ = CoroutineScope(Dispatchers.IO).launch {
            host.withGridCacheLock {
                host.withStreamingCacheResetLocked(resetStreamingCache = true) {}
            }
            resetDone.complete(Unit)
        }
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            resetDone.isCompleted && host.activeExoPlayerRegistry.activeCount() == 1
        }
        composeRule.waitForIdle()

        assertEquals(
            "ParcelVideoPlayerDialog must recreate and register a new ExoPlayer after generation bump",
            1,
            host.activeExoPlayerRegistry.activeCount(),
        )

        // Pre-release again and change activeGridCacheKey.
        val nextKey = if (host.activeGridCacheKey.value == "osgrid") "agni" else "osgrid"
        composeRule.runOnUiThread {
            host.activeExoPlayerRegistry.releaseVideoOverlaysForCacheReset()
            host.activeGridCacheKey.value = nextKey
        }
        composeRule.waitForIdle()

        assertEquals(
            "ParcelVideoPlayerDialog must recreate and register a new ExoPlayer after grid cache key change",
            1,
            host.activeExoPlayerRegistry.activeCount(),
        )
    }
}
