package app.linkpoint.viewer

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.login.Grid
import app.linkpoint.viewer.data.SettingsBackupCodec
import app.linkpoint.viewer.data.SettingsBackupParseResult
import app.linkpoint.viewer.data.SettingsCategory
import app.linkpoint.viewer.media.ManagedExoPlayer
import app.linkpoint.viewer.media.MediaPlayerRole
import app.linkpoint.viewer.media.VideoTrackCaps
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
@LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
class ViewerHostStreamingCacheResetRobolectricTest {

    private class SpyVideoOverlayPlayer(
        private val events: CopyOnWriteArrayList<String>,
        private val label: String = "video_release",
    ) : ManagedExoPlayer {
        override val role: MediaPlayerRole = MediaPlayerRole.VIDEO_OVERLAY
        override val isPrimaryAudio: Boolean = false
        override var isAlive: Boolean = true
        override var isPlaying: Boolean = true

        val releasedOnMainThread = AtomicBoolean(false)
        val releaseCount = AtomicInteger(0)

        override fun applyVideoTrackCaps(caps: VideoTrackCaps) = Unit

        override fun pauseAndClearBuffers() = Unit

        override fun stopPlayback() = Unit

        override fun releaseForCacheReset() {
            releasedOnMainThread.set(Looper.myLooper() === Looper.getMainLooper())
            val _ = releaseCount.incrementAndGet()
            isPlaying = false
            isAlive = false
            val _ = events.add(label)
        }
    }

    private fun awaitGridCacheIdleBlocking(host: ViewerHost) {
        val done = CompletableDeferred<Unit>()
        val _ = CoroutineScope(Dispatchers.IO).launch {
            host.awaitGridCacheIdle()
            done.complete(Unit)
        }
        runBlocking { withTimeout(10_000L) { done.await() } }
    }

    private fun awaitCacheOperationNotRunning(host: ViewerHost) {
        runBlocking {
            withTimeout(10_000L) {
                val _ = host.cacheOperationState.first { it !is CacheOperationState.Running }
            }
        }
        awaitGridCacheIdleBlocking(host)
    }

    private fun switchOnIoBlocking(host: ViewerHost, grid: Grid) {
        val done = CompletableDeferred<Unit>()
        val _ = CoroutineScope(Dispatchers.IO).launch {
            host.switchActiveGridCache(grid)
            done.complete(Unit)
        }
        runBlocking { withTimeout(10_000L) { done.await() } }
    }

    @Test
    fun applyCacheTotalLimitMbAsyncReleasesAndReconnectsEvenWhenStreamingUsageIsZero() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        awaitGridCacheIdleBlocking(host)

        val events = CopyOnWriteArrayList<String>()
        val audioReleaseMain = AtomicBoolean(false)
        val audioReconnectMain = AtomicBoolean(false)
        host.parcelAudio.onCacheResetReleaseForTesting = {
            audioReleaseMain.set(Looper.myLooper() === Looper.getMainLooper())
            val _ = events.add("audio_release")
        }
        host.parcelAudio.onCacheResetReconnectForTesting = {
            audioReconnectMain.set(Looper.myLooper() === Looper.getMainLooper())
            val _ = events.add("audio_reconnect")
        }
        host.streamingCache.onBeforeSimpleCacheReleaseForTesting = {
            val _ = events.add("simple_cache_release")
        }

        try {
            // Ensure streaming usage is 0 bytes (below any new limit).
            host.streamingCache.clearStreamingCache()
            assertEquals(0L, host.streamingCache.streamingBytesUsed())
            events.clear()

            val currentLimitMb = host.prefs.cacheTotalLimitMb
            val newLimitMb = if (currentLimitMb == 1024) 2048 else 1024
            val genBefore = host.streamingCacheGeneration.value
            val overlay = SpyVideoOverlayPlayer(events)
            host.activeExoPlayerRegistry.register(overlay)

            val job = host.applyCacheTotalLimitMbAsync(newLimitMb)
            runBlocking { withTimeout(10_000L) { job.join() } }

            assertEquals("Generation must increment after streaming limit change", genBefore + 1L, host.streamingCacheGeneration.value)
            assertEquals("VIDEO_OVERLAY must be released once", 1, overlay.releaseCount.get())
            assertTrue("VIDEO_OVERLAY must be released on main thread", overlay.releasedOnMainThread.get())
            assertTrue("ParcelAudio release must run on main thread", audioReleaseMain.get())
            assertTrue("ParcelAudio reconnect must run on main thread", audioReconnectMain.get())
            assertEquals("VIDEO_OVERLAY must be unregistered", 0, host.activeExoPlayerRegistry.activeCount())

            val audioRelIdx = events.indexOf("audio_release")
            val videoRelIdx = events.indexOf("video_release")
            val cacheRelIdx = events.indexOf("simple_cache_release")
            val audioRecIdx = events.indexOf("audio_reconnect")
            assertTrue("Expected all teardown/reconfigure/reconnect events, got $events", audioRelIdx >= 0 && videoRelIdx >= 0 && cacheRelIdx >= 0 && audioRecIdx >= 0)
            assertTrue("audio_release must happen before simple_cache_release: $events", audioRelIdx < cacheRelIdx)
            assertTrue("video_release must happen before simple_cache_release: $events", videoRelIdx < cacheRelIdx)
            assertTrue("simple_cache_release must happen before audio_reconnect: $events", cacheRelIdx < audioRecIdx)

            // Re-applying the exact same limit must be a no-op (no reset, no generation bump).
            events.clear()
            val unchangedOverlay = SpyVideoOverlayPlayer(events, label = "unchanged_video")
            host.activeExoPlayerRegistry.register(unchangedOverlay)
            val sameJob = host.applyCacheTotalLimitMbAsync(newLimitMb)
            runBlocking { withTimeout(10_000L) { sameJob.join() } }

            assertEquals("Generation must not change when limit is unchanged", genBefore + 1L, host.streamingCacheGeneration.value)
            assertEquals("Unchanged limit must not release video overlay", 0, unchangedOverlay.releaseCount.get())
            assertTrue("Unchanged limit must not trigger any reset events: $events", events.isEmpty())
            host.activeExoPlayerRegistry.unregister(unchangedOverlay)
        } finally {
            host.parcelAudio.onCacheResetReleaseForTesting = null
            host.parcelAudio.onCacheResetReconnectForTesting = null
            host.streamingCache.onBeforeSimpleCacheReleaseForTesting = null
        }
    }

    @Test
    fun setCacheBucketEnabledForNonStreamingBucketResetsWhenWeightedStreamingLimitChanges() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        awaitGridCacheIdleBlocking(host)

        // Ensure STREAMING and TEXTURES start enabled.
        host.setCacheBucketEnabled(CacheBucket.STREAMING, true)
        host.setCacheBucketEnabled(CacheBucket.TEXTURES, true)
        awaitGridCacheIdleBlocking(host)

        val events = CopyOnWriteArrayList<String>()
        host.parcelAudio.onCacheResetReleaseForTesting = { val _ = events.add("audio_release") }
        host.parcelAudio.onCacheResetReconnectForTesting = { val _ = events.add("audio_reconnect") }
        host.streamingCache.onBeforeSimpleCacheReleaseForTesting = { val _ = events.add("simple_cache_release") }

        try {
            val genBefore = host.streamingCacheGeneration.value
            val overlay = SpyVideoOverlayPlayer(events)
            host.activeExoPlayerRegistry.register(overlay)

            // Disabling TEXTURES redistributes weight and increases CacheBucket.STREAMING limit.
            host.setCacheBucketEnabled(CacheBucket.TEXTURES, false)
            awaitGridCacheIdleBlocking(host)

            assertEquals("Generation must increment when weighted streaming limit changes", genBefore + 1L, host.streamingCacheGeneration.value)
            assertEquals(1, overlay.releaseCount.get())
            assertTrue(overlay.releasedOnMainThread.get())
            assertTrue("audio_release must precede simple_cache_release: $events", events.indexOf("audio_release") in 0 until events.indexOf("simple_cache_release"))
            assertTrue("video_release must precede simple_cache_release: $events", events.indexOf("video_release") in 0 until events.indexOf("simple_cache_release"))
            assertTrue("audio_reconnect must follow simple_cache_release: $events", events.indexOf("audio_reconnect") > events.indexOf("simple_cache_release"))

            // Disable STREAMING (triggers reset), then toggle TEXTURES while STREAMING is disabled:
            // streamingLimitBytes stays 0L and streamingEnabled stays false -> must NOT reset!
            host.setCacheBucketEnabled(CacheBucket.STREAMING, false)
            awaitGridCacheIdleBlocking(host)
            val genWhileDisabled = host.streamingCacheGeneration.value
            events.clear()
            val idleOverlay = SpyVideoOverlayPlayer(events, label = "idle_video")
            host.activeExoPlayerRegistry.register(idleOverlay)

            host.setCacheBucketEnabled(CacheBucket.TEXTURES, true)
            awaitGridCacheIdleBlocking(host)

            assertEquals("Toggling TEXTURES while STREAMING is disabled must not bump generation", genWhileDisabled, host.streamingCacheGeneration.value)
            assertEquals(0, idleOverlay.releaseCount.get())
            assertTrue("No reset events expected while STREAMING is disabled: $events", events.isEmpty())
            host.activeExoPlayerRegistry.unregister(idleOverlay)
        } finally {
            host.parcelAudio.onCacheResetReleaseForTesting = null
            host.parcelAudio.onCacheResetReconnectForTesting = null
            host.streamingCache.onBeforeSimpleCacheReleaseForTesting = null
            host.setCacheBucketEnabled(CacheBucket.STREAMING, true)
            host.setCacheBucketEnabled(CacheBucket.TEXTURES, true)
            awaitGridCacheIdleBlocking(host)
        }
    }

    @Test
    fun allViewerHostCacheResetPathsAndSettingsRestoreTearDownVideoOverlaysAndIncrementGeneration() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        awaitGridCacheIdleBlocking(host)

        val events = CopyOnWriteArrayList<String>()
        host.streamingCache.onBeforeSimpleCacheReleaseForTesting = { val _ = events.add("simple_cache_release") }

        try {
            // 1. switchActiveGridCache (AGNI -> OSGRID)
            switchOnIoBlocking(host, Grid.AGNI)
            events.clear()
            var expectedGen = host.streamingCacheGeneration.value
            var overlay = SpyVideoOverlayPlayer(events)
            host.activeExoPlayerRegistry.register(overlay)
            switchOnIoBlocking(host, Grid.OSGRID)
            expectedGen += 1L
            assertEquals("switchActiveGridCache must increment generation", expectedGen, host.streamingCacheGeneration.value)
            assertEquals(1, overlay.releaseCount.get())
            assertTrue(overlay.releasedOnMainThread.get())
            assertTrue("video_release must precede simple_cache_release on grid switch: $events", events.indexOf("video_release") in 0 until events.indexOf("simple_cache_release"))

            // Switching to the same grid must NOT reset or bump generation.
            events.clear()
            val sameGridOverlay = SpyVideoOverlayPlayer(events)
            host.activeExoPlayerRegistry.register(sameGridOverlay)
            switchOnIoBlocking(host, Grid.OSGRID)
            assertEquals(expectedGen, host.streamingCacheGeneration.value)
            assertEquals(0, sameGridOverlay.releaseCount.get())
            host.activeExoPlayerRegistry.unregister(sameGridOverlay)

            // 2. clearCacheBucket(CacheBucket.TEXTURES) must NOT reset streaming cache or bump generation.
            events.clear()
            val texClearOverlay = SpyVideoOverlayPlayer(events)
            host.activeExoPlayerRegistry.register(texClearOverlay)
            host.clearCacheBucket(CacheBucket.TEXTURES)
            awaitCacheOperationNotRunning(host)
            assertEquals(expectedGen, host.streamingCacheGeneration.value)
            assertEquals(0, texClearOverlay.releaseCount.get())
            host.activeExoPlayerRegistry.unregister(texClearOverlay)

            // 3. clearCacheBucket(CacheBucket.STREAMING)
            events.clear()
            overlay = SpyVideoOverlayPlayer(events)
            host.activeExoPlayerRegistry.register(overlay)
            host.clearCacheBucket(CacheBucket.STREAMING)
            awaitCacheOperationNotRunning(host)
            expectedGen += 1L
            assertEquals("clearCacheBucket(STREAMING) must increment generation", expectedGen, host.streamingCacheGeneration.value)
            assertEquals(1, overlay.releaseCount.get())
            assertTrue(overlay.releasedOnMainThread.get())

            // 4. clearActiveGridCachesLocked (via clearAllCaches)
            events.clear()
            overlay = SpyVideoOverlayPlayer(events)
            host.activeExoPlayerRegistry.register(overlay)
            host.clearAllCaches()
            awaitCacheOperationNotRunning(host)
            expectedGen += 1L
            assertEquals("clearAllCaches must increment generation", expectedGen, host.streamingCacheGeneration.value)
            assertEquals(1, overlay.releaseCount.get())
            assertTrue(overlay.releasedOnMainThread.get())

            // 5. clearAllGridCaches
            events.clear()
            overlay = SpyVideoOverlayPlayer(events)
            host.activeExoPlayerRegistry.register(overlay)
            host.clearAllGridCaches()
            awaitCacheOperationNotRunning(host)
            expectedGen += 1L
            assertEquals("clearAllGridCaches must increment generation", expectedGen, host.streamingCacheGeneration.value)
            assertEquals(1, overlay.releaseCount.get())
            assertTrue(overlay.releasedOnMainThread.get())

            // 6. setCacheLocationExternal (toggle when external cache dir is available)
            if (host.hasExternalCacheDir) {
                val targetExternal = !host.prefs.cacheLocationExternal
                events.clear()
                overlay = SpyVideoOverlayPlayer(events)
                host.activeExoPlayerRegistry.register(overlay)
                host.setCacheLocationExternal(targetExternal)
                awaitCacheOperationNotRunning(host)
                expectedGen += 1L
                assertEquals("setCacheLocationExternal must increment generation", expectedGen, host.streamingCacheGeneration.value)
                assertEquals(1, overlay.releaseCount.get())
                assertTrue(overlay.releasedOnMainThread.get())
                assertTrue("video_release must precede simple_cache_release on storage move: $events", events.indexOf("video_release") in 0 until events.indexOf("simple_cache_release"))

                // Calling setCacheLocationExternal with the already-active location must NOT bump generation.
                events.clear()
                val sameLocOverlay = SpyVideoOverlayPlayer(events)
                host.activeExoPlayerRegistry.register(sameLocOverlay)
                host.setCacheLocationExternal(targetExternal)
                awaitCacheOperationNotRunning(host)
                assertEquals(expectedGen, host.streamingCacheGeneration.value)
                assertEquals(0, sameLocOverlay.releaseCount.get())
                host.activeExoPlayerRegistry.unregister(sameLocOverlay)
            }

            // 7. ViewerHostSettingsBackupController restore changing cacheTotalLimitMb
            val backupLimitMb = if (host.prefs.cacheTotalLimitMb == 512) 1024 else 512
            host.prefs.cacheTotalLimitMb = backupLimitMb
            val backupJson = host.exportSettingsBackupJson(setOf(SettingsCategory.ADVANCED_STORAGE))
            val parsed = SettingsBackupCodec.decode(backupJson)
            assertTrue("Expected valid settings backup JSON", parsed is SettingsBackupParseResult.Success)
            val backupDoc = (parsed as SettingsBackupParseResult.Success).document

            // Restore current limit to something different before importing the backup.
            val preRestoreLimitMb = if (backupLimitMb == 512) 2048 else 512
            val preJob = host.applyCacheTotalLimitMbAsync(preRestoreLimitMb)
            runBlocking { withTimeout(10_000L) { preJob.join() } }
            expectedGen = host.streamingCacheGeneration.value

            events.clear()
            overlay = SpyVideoOverlayPlayer(events)
            host.activeExoPlayerRegistry.register(overlay)
            val _ = host.importSettingsBackup(backupDoc, setOf(SettingsCategory.ADVANCED_STORAGE))
            awaitGridCacheIdleBlocking(host)
            expectedGen += 1L
            assertEquals("Settings restore changing cache limit must increment generation", expectedGen, host.streamingCacheGeneration.value)
            assertEquals(1, overlay.releaseCount.get())
            assertTrue(overlay.releasedOnMainThread.get())
            assertTrue("video_release must precede simple_cache_release on settings restore: $events", events.indexOf("video_release") in 0 until events.indexOf("simple_cache_release"))
            assertFalse("Overlay must not remain alive after teardown", overlay.isAlive)
        } finally {
            host.streamingCache.onBeforeSimpleCacheReleaseForTesting = null
        }
    }
}
