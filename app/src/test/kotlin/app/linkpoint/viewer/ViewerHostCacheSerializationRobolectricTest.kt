package app.linkpoint.viewer

import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.TestSignal
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.env.Env
import app.linkpoint.core.env.EnvironmentSerializer
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.model.ViewerNotice
import app.linkpoint.core.net.AutoReconnectState
import app.linkpoint.core.scene.AssetBlacklistEntry
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.tools.AoProfile
import app.linkpoint.core.tools.AoRuntimeState
import app.linkpoint.core.tools.AoSet
import app.linkpoint.viewer.data.CachedOutfitMetadata
import app.linkpoint.viewer.data.GroupSilenceDuration
import app.linkpoint.viewer.data.WebViewProfileBackend
import app.linkpoint.viewer.world.WorldRenderEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.lang.reflect.Proxy
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ViewerHostCacheSerializationRobolectricTest {

    private class ControllableWebViewBackend : WebViewProfileBackend {
        val profiles: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())
        val clearedProfiles = CopyOnWriteArrayList<String>()
        val deletedProfiles = CopyOnWriteArrayList<String>()

        @Volatile
        var defaultProfileClearCount: Int = 0
        val changed = TestSignal()

        private val pauseOnClearProfile = AtomicReference<String?>(null)
        private val clearEntered = AtomicReference<CountDownLatch?>(null)
        private val clearRelease = AtomicReference<CountDownLatch?>(null)

        private val pauseOnMultiProfileCheck = AtomicReference<CountDownLatch?>(null)
        private val multiProfileEntered = AtomicReference<CountDownLatch?>(null)

        fun armPauseOnClearProfile(profileName: String): Pair<CountDownLatch, CountDownLatch> {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            clearEntered.set(entered)
            clearRelease.set(release)
            pauseOnClearProfile.set(profileName)
            return entered to release
        }

        fun armPauseOnNextMultiProfileCheck(): Pair<CountDownLatch, CountDownLatch> {
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            multiProfileEntered.set(entered)
            pauseOnMultiProfileCheck.set(release)
            return entered to release
        }

        override fun isMultiProfileSupported(): Boolean {
            val release = pauseOnMultiProfileCheck.getAndSet(null)
            if (release != null) {
                multiProfileEntered.getAndSet(null)?.countDown()
                val _ = release.await(10, TimeUnit.SECONDS)
            }
            return true
        }

        override fun setProfile(webView: WebView, profileName: String) {
            val _ = profiles.add(profileName)
            changed.signal()
        }

        override fun getAllProfileNames(): List<String> = profiles.toList()

        override fun clearProfileData(profileName: String) {
            val armed = pauseOnClearProfile.get()
            if (armed == profileName && pauseOnClearProfile.compareAndSet(armed, null)) {
                clearEntered.getAndSet(null)?.countDown()
                val _ = clearRelease.getAndSet(null)?.await(10, TimeUnit.SECONDS)
            }
            val _ = clearedProfiles.add(profileName)
            changed.signal()
        }

        override fun deleteProfile(profileName: String): Boolean {
            val _ = deletedProfiles.add(profileName)
            val removed = profiles.remove(profileName)
            changed.signal()
            return removed
        }

        override fun clearDefaultProfileData() {
            defaultProfileClearCount++
            changed.signal()
        }

        override fun clearWebViewHttpCache(webView: WebView) {
            changed.signal()
        }
    }

    private fun switchOnIoBlocking(host: ViewerHost, grid: Grid) {
        val done = CompletableDeferred<Unit>()
        val _ = CoroutineScope(Dispatchers.IO).launch {
            host.switchActiveGridCache(grid)
            done.complete(Unit)
        }
        runBlocking { withTimeout(10_000L) { done.await() } }
    }

    private fun awaitIdleBlocking(host: ViewerHost) {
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
    }

    private fun seedGridData(host: ViewerHost, grid: Grid, textureKey: String, payload: ByteArray) {
        host.caches.setDiskSpacePolicy(host.caches.diskSpacePolicy().copy(autoPurgeEnabled = false))
        switchOnIoBlocking(host, grid)
        assertTrue(
            "Seeded texture must be written synchronously to disk",
            host.caches.textures.putImmediate(textureKey, payload),
        )
        host.prefs.saveRecentTeleportLocations(
            grid.key,
            listOf(
                TeleportHistoryEntry(
                    regionName = "Region_${grid.key}",
                    regionHandle = 123456L,
                    x = 128f,
                    y = 128f,
                    z = 25f,
                    timestampMs = 1_700_000_000_000L,
                ),
            ),
        )
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun overlappingClearAllCachesAndSwitchActiveGridNeverSplitsWipe() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            val agniPayload = "agni-texture-bytes".toByteArray()
            val osgridPayload = "osgrid-texture-bytes".toByteArray()

            // Case A: clearAllCaches acquires gridCacheMutex first and pauses during Main-thread
            // WebView clearing while switchActiveGridCache(OSGRID) arrives concurrently.
            seedGridData(host, Grid.OSGRID, "tex_osgrid", osgridPayload)
            seedGridData(host, Grid.AGNI, "tex_agni", agniPayload)
            backend.profiles.addAll(listOf("grid_agni", "grid_osgrid"))
            backend.clearedProfiles.clear()

            val (clearEntered, releaseClear) = backend.armPauseOnClearProfile("grid_agni")
            host.clearAllCaches()
            assertTrue(
                "clearAllCaches must enter clearProfileData for grid_agni (active=${host.caches.activeGridKey()}, flow=${host.activeGridCacheKey.value}, cleared=${backend.clearedProfiles})",
                clearEntered.await(10, TimeUnit.SECONDS),
            )

            val switchDone = CompletableDeferred<Unit>()
            val _ = CoroutineScope(Dispatchers.IO).launch {
                host.switchActiveGridCache(Grid.OSGRID)
                switchDone.complete(Unit)
            }
            assertFalse(
                "switchActiveGridCache must wait on gridCacheMutex while clearAllCaches holds it",
                switchDone.isCompleted,
            )
            assertEquals(Grid.AGNI.key, host.caches.activeGridKey())

            releaseClear.countDown()
            runBlocking { withTimeout(10_000L) { switchDone.await() } }
            awaitIdleBlocking(host)

            assertEquals(Grid.OSGRID.key, host.caches.activeGridKey())
            assertEquals(listOf("grid_agni"), backend.clearedProfiles)
            assertTrue("grid_osgrid profile must stay intact", "grid_osgrid" in backend.profiles)
            assertArrayEquals(
                "osgrid disk cache must survive agni clearAllCaches",
                osgridPayload,
                host.caches.textures.get("tex_osgrid"),
            )
            assertEquals(
                "osgrid session prefs must survive agni clearAllCaches",
                1,
                host.prefs.loadRecentTeleportLocations(Grid.OSGRID.key).size,
            )
            assertTrue(
                "agni session prefs must be cleared",
                host.prefs.loadRecentTeleportLocations(Grid.AGNI.key).isEmpty(),
            )
            switchOnIoBlocking(host, Grid.AGNI)
            assertNull("agni disk cache must be cleared", host.caches.textures.get("tex_agni"))

            // Case B: switchActiveGridCache(OSGRID) acquires gridCacheMutex first while
            // activeGridCacheKey is still AGNI, and clearAllCaches() is called before the switch finishes.
            seedGridData(host, Grid.OSGRID, "tex_osgrid_b", osgridPayload)
            seedGridData(host, Grid.AGNI, "tex_agni_b", agniPayload)
            backend.profiles.addAll(listOf("grid_agni", "grid_osgrid"))
            backend.clearedProfiles.clear()

            val (switchEntered, releaseSwitch) = backend.armPauseOnNextMultiProfileCheck()
            val switchB = CompletableDeferred<Unit>()
            val _ = CoroutineScope(Dispatchers.IO).launch {
                host.switchActiveGridCache(Grid.OSGRID)
                switchB.complete(Unit)
            }
            assertTrue("switchActiveGridCache must enter onGridSwitched", switchEntered.await(10, TimeUnit.SECONDS))
            assertEquals(Grid.AGNI.key, host.activeGridCacheKey.value)

            // Snapshots AGNI at call time; must clear only AGNI as inactive after switch completes.
            host.clearAllCaches()

            releaseSwitch.countDown()
            runBlocking { withTimeout(10_000L) { switchB.await() } }
            awaitIdleBlocking(host)

            assertEquals(Grid.OSGRID.key, host.caches.activeGridKey())
            assertFalse("osgrid WebView profile must not be cleared", "grid_osgrid" in backend.clearedProfiles)
            assertArrayEquals(
                "osgrid disk cache must stay intact when snapshotted AGNI clear runs after switch",
                osgridPayload,
                host.caches.textures.get("tex_osgrid_b"),
            )
            assertEquals(
                "osgrid session prefs must stay intact",
                1,
                host.prefs.loadRecentTeleportLocations(Grid.OSGRID.key).size,
            )
            assertTrue(
                "snapshotted AGNI session prefs must be cleared as inactive",
                host.prefs.loadRecentTeleportLocations(Grid.AGNI.key).isEmpty(),
            )
            switchOnIoBlocking(host, Grid.AGNI)
            assertNull("snapshotted AGNI disk cache must be cleared as inactive", host.caches.textures.get("tex_agni_b"))
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun overlappingClearGridCacheAndSwitchActiveGridRunsFullActiveTeardown() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            val agniPayload = "agni-keep".toByteArray()
            val osgridPayload = "osgrid-wipe".toByteArray()
            seedGridData(host, Grid.OSGRID, "tex_osgrid_target", osgridPayload)
            seedGridData(host, Grid.AGNI, "tex_agni_keep", agniPayload)
            backend.profiles.addAll(listOf("grid_agni", "grid_osgrid"))
            backend.clearedProfiles.clear()

            // Start switching to OSGRID and pause while gridCacheMutex is held.
            val (switchEntered, releaseSwitch) = backend.armPauseOnNextMultiProfileCheck()
            val switchDone = CompletableDeferred<Unit>()
            val _ = CoroutineScope(Dispatchers.IO).launch {
                host.switchActiveGridCache(Grid.OSGRID)
                switchDone.complete(Unit)
            }
            assertTrue("switchActiveGridCache must reach onGridSwitched", switchEntered.await(10, TimeUnit.SECONDS))

            // Request clearGridCache(osgrid) while OSGRID is becoming active.
            host.clearGridCache(Grid.OSGRID.key)

            releaseSwitch.countDown()
            runBlocking { withTimeout(10_000L) { switchDone.await() } }

            // Because clearGridCache checks activeGridKey inside gridCacheMutex, it must run the
            // full active-grid teardown (including WebView storage clear) instead of falling back
            // to an uncoordinated AssetCacheManager.clearGrid -> clearAll().
            backend.changed.awaitConditionBlocking(what = "grid_osgrid cleared via full active teardown") {
                "grid_osgrid" in backend.clearedProfiles
            }
            awaitIdleBlocking(host)

            assertEquals(Grid.OSGRID.key, host.caches.activeGridKey())
            assertTrue("grid_osgrid must be cleared via WebView active teardown", "grid_osgrid" in backend.clearedProfiles)
            assertFalse("grid_agni must not be cleared", "grid_agni" in backend.clearedProfiles)
            assertNull("osgrid disk cache must be cleared", host.caches.textures.get("tex_osgrid_target"))
            assertTrue(
                "osgrid session prefs must be cleared",
                host.prefs.loadRecentTeleportLocations(Grid.OSGRID.key).isEmpty(),
            )

            // Verify agni remained untouched.
            switchOnIoBlocking(host, Grid.AGNI)
            assertArrayEquals(agniPayload, host.caches.textures.get("tex_agni_keep"))
            assertEquals(1, host.prefs.loadRecentTeleportLocations(Grid.AGNI.key).size)
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun refreshCacheOverviewSerializesBehindActiveClearAndPublishesPostClearTotals() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            val agniPayload = "agni-refresh-serialization-bytes".toByteArray()
            seedGridData(host, Grid.AGNI, "tex_agni_refresh", agniPayload)
            backend.profiles.add("grid_agni")
            backend.clearedProfiles.clear()

            host.refreshCacheOverview()
            val initialRefreshJob = requireNotNull(host.lastCacheOverviewRefreshJob)
            runBlocking { withTimeout(10_000L) { initialRefreshJob.join() } }
            val preClearTexturesBytes = host.cacheOverview.value.buckets
                .first { it.bucket == CacheBucket.TEXTURES }
                .bytesUsed
            assertTrue(
                "Pre-clear cacheOverview must include seeded AGNI texture bytes",
                preClearTexturesBytes >= agniPayload.size.toLong(),
            )

            // Pause clearAllCaches while it holds gridCacheMutex and trigger refreshCacheOverview concurrently.
            val (clearEntered, releaseClear) = backend.armPauseOnClearProfile("grid_agni")
            host.clearAllCaches()
            assertTrue(
                "clearAllCaches must enter clearProfileData for grid_agni",
                clearEntered.await(10, TimeUnit.SECONDS),
            )

            host.refreshCacheOverview()
            val concurrentRefreshJob = requireNotNull(host.lastCacheOverviewRefreshJob)
            assertFalse(
                "refreshCacheOverview must wait on gridCacheMutex while clearAllCaches holds it",
                concurrentRefreshJob.isCompleted,
            )

            releaseClear.countDown()
            runBlocking { withTimeout(10_000L) { concurrentRefreshJob.join() } }
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)

            val postClearOverview = host.cacheOverview.value
            val postClearTexturesBytes = postClearOverview.buckets
                .first { it.bucket == CacheBucket.TEXTURES }
                .bytesUsed
            assertEquals(
                "Post-clear cacheOverview must report 0 bytes in TEXTURES bucket",
                0L,
                postClearTexturesBytes,
            )
            assertEquals(
                "Post-clear cacheOverview activeGridBytesUsed must match caches.overview()",
                host.caches.overview().activeGridBytesUsed,
                postClearOverview.activeGridBytesUsed,
            )
            assertNull("Seeded AGNI texture must be cleared from disk", host.caches.textures.get("tex_agni_refresh"))
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun clearCacheBucketAbortsWhenActiveGridChangesBeforeLock() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            val osgridPayload = "osgrid-bucket-keep".toByteArray()
            val agniPayload = "agni-bucket-stale".toByteArray()
            seedGridData(host, Grid.OSGRID, "tex_osgrid_bucket", osgridPayload)
            seedGridData(host, Grid.AGNI, "tex_agni_bucket", agniPayload)

            val (switchEntered, releaseSwitch) = backend.armPauseOnNextMultiProfileCheck()
            val switchDone = CompletableDeferred<Unit>()
            val _ = CoroutineScope(Dispatchers.IO).launch {
                host.switchActiveGridCache(Grid.OSGRID)
                switchDone.complete(Unit)
            }
            assertTrue("switchActiveGridCache must reach onGridSwitched", switchEntered.await(10, TimeUnit.SECONDS))
            assertEquals(Grid.AGNI.key, host.activeGridCacheKey.value)

            // Snapshots AGNI before locking; once switch completes and OSGRID is active, this must abort.
            host.clearCacheBucket(CacheBucket.TEXTURES)

            releaseSwitch.countDown()
            runBlocking { withTimeout(10_000L) { switchDone.await() } }
            awaitIdleBlocking(host)

            assertEquals(Grid.OSGRID.key, host.caches.activeGridKey())
            assertArrayEquals(
                "Stale AGNI clearCacheBucket must not wipe OSGRID's texture bucket",
                osgridPayload,
                host.caches.textures.get("tex_osgrid_bucket"),
            )
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun interleavedCacheConfigAndClearsWithGridSwitchesKeepControllersAligned() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            switchOnIoBlocking(host, Grid.AGNI)
            host.caches.downloads.put("dl_seed", "seed-bytes".toByteArray())

            val switchesDone = CompletableDeferred<Unit>()
            val _ = CoroutineScope(Dispatchers.IO).launch {
                host.switchActiveGridCache(Grid.OSGRID)
                host.switchActiveGridCache(Grid.AGNI)
                host.switchActiveGridCache(Grid.ADITI)
                switchesDone.complete(Unit)
            }

            // Interleave all cache configuration & clear operations concurrently with grid switches.
            // Wait for each busy-guarded cache mutation to leave Running before starting the next
            // so CacheOperationCoordinator's non-queueing guard accepts each step while grid
            // switches continue running concurrently on Dispatchers.IO.
            host.setCacheLocationExternal(true)
            host.setCacheBucketEnabled(CacheBucket.TEXTURES, false)
            host.setCacheTotalLimitMb(512)
            awaitCacheOperationNotRunning(host)
            host.clearCacheBucket(CacheBucket.DOWNLOADS)
            awaitCacheOperationNotRunning(host)
            host.clearAllGridCaches()
            host.setCacheBucketEnabled(CacheBucket.TEXTURES, true)
            awaitCacheOperationNotRunning(host)
            host.setCacheLocationExternal(false)
            awaitCacheOperationNotRunning(host)

            runBlocking { withTimeout(15_000L) { switchesDone.await() } }
            backend.changed.awaitConditionBlocking(what = "clearAllGridCaches completed") {
                backend.defaultProfileClearCount >= 1
            }
            // Run a final switch to a deterministic grid after all queued operations to ensure all
            // prior coroutines have drained through gridCacheMutex and controllers are synchronized.
            switchOnIoBlocking(host, Grid.ADITI)
            awaitIdleBlocking(host)

            val finalKey = GridCacheKey.fromGrid(Grid.ADITI)
            val expectedRoot = host.caches.rootDirectory()
            assertEquals(finalKey, host.caches.activeGridKey())
            assertEquals(finalKey, host.activeGridCacheKey.value)
            assertTrue("Final active grid root directory must exist: $expectedRoot", expectedRoot.exists())
            assertEquals(finalKey, expectedRoot.name)
            assertEquals(
                "SoundController cache directory must match final active grid root",
                File(expectedRoot, "sound_stage").absolutePath,
                host.soundController.currentCacheDirectory().absolutePath,
            )
            assertEquals(
                "StreamingCacheController root directory must match final active grid root",
                expectedRoot.absolutePath,
                host.streamingCache.currentRootDir().absolutePath,
            )
            assertNotNull(host.caches.overview())
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun cacheClearsIncrementMapTileTrimSignalAndClearSettingsAssets() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            switchOnIoBlocking(host, Grid.AGNI)
            awaitIdleBlocking(host)

            // 1. Clearing DOWNLOADS increments mapTileCacheTrimSignal.
            val beforeDownloads = host.mapTileCacheTrimSignal.value
            host.clearCacheBucket(CacheBucket.DOWNLOADS)
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)
            val afterDownloads = host.mapTileCacheTrimSignal.value
            assertTrue(
                "clearCacheBucket(DOWNLOADS) must increment mapTileCacheTrimSignal (before=$beforeDownloads, after=$afterDownloads)",
                afterDownloads > beforeDownloads,
            )

            // 2. Active-grid clearAllCaches increments mapTileCacheTrimSignal.
            host.clearAllCaches()
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)
            val afterActiveGrid = host.mapTileCacheTrimSignal.value
            assertTrue(
                "clearAllCaches() must increment mapTileCacheTrimSignal (before=$afterDownloads, after=$afterActiveGrid)",
                afterActiveGrid > afterDownloads,
            )

            // 3. All-grid clearAllGridCaches increments mapTileCacheTrimSignal.
            host.clearAllGridCaches()
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)
            val afterAllGrids = host.mapTileCacheTrimSignal.value
            assertTrue(
                "clearAllGridCaches() must increment mapTileCacheTrimSignal (before=$afterActiveGrid, after=$afterAllGrids)",
                afterAllGrids > afterActiveGrid,
            )

            // 4. Clearing MESHES_ASSETS clears parsed in-memory EEP settings as well as disk files.
            val settingsId = UUID.randomUUID()
            val skyXml = EnvironmentSerializer.toSettingsAssetXml(
                EnvironmentSerializer.skyToLlsd(Env.DEFAULT_SKY, "Cached Test Sky"),
            )
            assertTrue(
                "Seeded EEP settings asset must persist to meshesAssets disk cache",
                host.caches.meshesAssets.putImmediate("settings_$settingsId", skyXml.toByteArray(Charsets.UTF_8)),
            )
            val loaded = runBlocking { withTimeout(10_000L) { host.session.settingsAssets.fetch(settingsId) } }
            assertEquals("Cached Test Sky", loaded.name)
            assertNotNull(host.session.settingsAssets.peek(settingsId))

            host.clearCacheBucket(CacheBucket.MESHES_ASSETS)
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)
            assertNull(
                "clearCacheBucket(MESHES_ASSETS) must clear session.settingsAssets in memory",
                host.session.settingsAssets.peek(settingsId),
            )
            assertNull(
                "clearCacheBucket(MESHES_ASSETS) must delete backed settings asset on disk",
                host.caches.meshesAssets.get("settings_$settingsId"),
            )
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun reloadPreferencesFromStoreSerializesWithSwitchActiveGridAndPreservesStreamingRoot() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        val originalLimitMb = host.prefs.cacheTotalLimitMb
        val originalAutoPurge = host.prefs.cacheAutoPurgeEnabled
        val originalMinFreeMb = host.prefs.cacheMinFreeDiskMb
        val originalStreamingEnabled = host.prefs.isCacheBucketEnabled(CacheBucket.STREAMING)

        try {
            switchOnIoBlocking(host, Grid.AGNI)
            awaitIdleBlocking(host)

            // Pause switchActiveGridCache(OSGRID) while it holds gridCacheMutex.
            val (switchEntered, releaseSwitch) = backend.armPauseOnNextMultiProfileCheck()
            val switchDone = CompletableDeferred<Unit>()
            val _ = CoroutineScope(Dispatchers.IO).launch {
                host.switchActiveGridCache(Grid.OSGRID)
                switchDone.complete(Unit)
            }
            assertTrue("switchActiveGridCache must reach onGridSwitched", switchEntered.await(10, TimeUnit.SECONDS))

            // Simulate settings restore while grid switch is in flight.
            val restoredLimitMb = 768
            val restoredMinFreeMb = 128
            host.prefs.cacheTotalLimitMb = restoredLimitMb
            host.prefs.cacheAutoPurgeEnabled = true
            host.prefs.cacheMinFreeDiskMb = restoredMinFreeMb
            host.prefs.setCacheBucketEnabled(CacheBucket.STREAMING, false)
            host.reloadPreferencesFromStore()

            releaseSwitch.countDown()
            runBlocking { withTimeout(10_000L) { switchDone.await() } }
            awaitIdleBlocking(host)

            val expectedKey = GridCacheKey.fromGrid(Grid.OSGRID)
            val expectedRoot = host.caches.rootDirectory()
            assertEquals(expectedKey, host.caches.activeGridKey())
            assertEquals(expectedKey, host.activeGridCacheKey.value)
            assertEquals(
                "reloadPreferencesFromStore must not overwrite StreamingCacheController with a stale grid root",
                expectedRoot.absolutePath,
                host.streamingCache.currentRootDir().absolutePath,
            )
            assertEquals(restoredLimitMb.toLong() * AssetCacheManager.BYTES_PER_MIB, host.caches.totalLimitBytes())
            assertTrue(host.caches.diskSpacePolicy().autoPurgeEnabled)
            assertEquals(
                restoredMinFreeMb.toLong() * AssetCacheManager.BYTES_PER_MIB,
                host.caches.diskSpacePolicy().minFreeDiskBytes,
            )
            assertFalse(host.caches.isBucketEnabled(CacheBucket.STREAMING))
        } finally {
            host.prefs.cacheTotalLimitMb = originalLimitMb
            host.prefs.cacheAutoPurgeEnabled = originalAutoPurge
            host.prefs.cacheMinFreeDiskMb = originalMinFreeMb
            host.prefs.setCacheBucketEnabled(CacheBucket.STREAMING, originalStreamingEnabled)
            host.reloadPreferencesFromStore()
            awaitIdleBlocking(host)
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun cachePolicyUpdatesAndMaintenanceSerializeAgainstSwitchActiveGridWithoutDeadlock() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        val originalAutoPurge = host.prefs.cacheAutoPurgeEnabled
        val originalMinFreeMb = host.prefs.cacheMinFreeDiskMb

        try {
            seedGridData(host, Grid.OSGRID, "tex_osgrid_maint", "osgrid-maint-bytes".toByteArray())
            seedGridData(host, Grid.AGNI, "tex_agni_maint", "agni-maint-bytes".toByteArray())

            // Case A: switchActiveGridCache(OSGRID) holds gridCacheMutex while policy updates and
            // manual maintenance arrive concurrently.
            val (switchEntered, releaseSwitch) = backend.armPauseOnNextMultiProfileCheck()
            val switchDone = CompletableDeferred<Unit>()
            val _ = CoroutineScope(Dispatchers.IO).launch {
                host.switchActiveGridCache(Grid.OSGRID)
                switchDone.complete(Unit)
            }
            assertTrue("switchActiveGridCache must reach onGridSwitched", switchEntered.await(10, TimeUnit.SECONDS))

            host.setCacheAutoPurgeEnabled(true)
            host.setCacheMinFreeDiskMb(256)
            host.runBackgroundCacheMaintenanceNow()

            releaseSwitch.countDown()
            runBlocking { withTimeout(10_000L) { switchDone.await() } }
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)

            val expectedRoot = host.caches.rootDirectory()
            assertEquals(GridCacheKey.fromGrid(Grid.OSGRID), host.caches.activeGridKey())
            assertEquals(expectedRoot.absolutePath, host.streamingCache.currentRootDir().absolutePath)
            assertTrue(host.caches.diskSpacePolicy().autoPurgeEnabled)
            assertEquals(
                256L * AssetCacheManager.BYTES_PER_MIB,
                host.caches.diskSpacePolicy().minFreeDiskBytes,
            )
            assertTrue(
                "Manual maintenance sweep should have recorded lastSweepMs",
                host.backgroundCacheTelemetry.value.lastSweepMs > 0L,
            )

            // Case B: runBackgroundCacheMaintenanceNow() acquires gridCacheMutex first and pauses
            // during its sweep while switchActiveGridCache(AGNI) arrives concurrently.
            host.streamingCache.clearStreamingCache()
            val originalScanner = host.streamingCache.directorySizeScanner
            val hookEntered = CountDownLatch(1)
            val hookRelease = CountDownLatch(1)
            host.streamingCache.directorySizeScanner = { dir ->
                if (hookEntered.count > 0L) {
                    hookEntered.countDown()
                    val _ = hookRelease.await(10, TimeUnit.SECONDS)
                }
                originalScanner(dir)
            }
            try {
                host.runBackgroundCacheMaintenanceNow()
                assertTrue(
                    "runBackgroundCacheMaintenanceNow must enter directorySizeScanner while holding gridCacheMutex",
                    hookEntered.await(10, TimeUnit.SECONDS),
                )

                val switchBackDone = CompletableDeferred<Unit>()
                val _ = CoroutineScope(Dispatchers.IO).launch {
                    host.switchActiveGridCache(Grid.AGNI)
                    switchBackDone.complete(Unit)
                }
                assertFalse(
                    "switchActiveGridCache must wait on gridCacheMutex while maintenance holds it",
                    switchBackDone.isCompleted,
                )

                hookRelease.countDown()
                runBlocking { withTimeout(10_000L) { switchBackDone.await() } }
                awaitCacheOperationNotRunning(host)
                awaitIdleBlocking(host)

                assertEquals(GridCacheKey.fromGrid(Grid.AGNI), host.caches.activeGridKey())
                assertEquals(
                    host.caches.rootDirectory().absolutePath,
                    host.streamingCache.currentRootDir().absolutePath,
                )
            } finally {
                host.streamingCache.directorySizeScanner = originalScanner
            }
        } finally {
            host.setCacheAutoPurgeEnabled(originalAutoPurge)
            host.setCacheMinFreeDiskMb(originalMinFreeMb)
            awaitIdleBlocking(host)
            host.webViewStorage.backend = originalBackend
        }
    }

    private fun seedPopulatedAccountFlows(host: ViewerHost): Pair<UUID, UUID> {
        val pinnedId = UUID.randomUUID()
        val permanentAssetId = UUID.randomUUID()
        val temporaryAssetId = UUID.randomUUID()
        host.pinnedOutfitIds.value = setOf(pinnedId)
        host.aoProfile.value = AoProfile(
            enabled = true,
            activeSetId = "custom_ao",
            sets = listOf(AoSet(id = "custom_ao", name = "Custom AO")),
        )
        host.aoRuntime.value = AoRuntimeState(
            enabled = true,
            activeSetId = "custom_ao",
            activeSetName = "Custom AO",
            playingName = "WalkCycle",
        )
        host.assetBlacklistStore.loadPermanent(
            entries = listOf(
                AssetBlacklistEntry(
                    id = permanentAssetId,
                    name = "Permanent Derender",
                    type = AssetBlacklistType.OBJECT,
                    regionName = "Sandbox",
                    timestampMs = 1_700_000_000_000L,
                ),
            ),
            clearTemporary = true,
        )
        val _ = host.assetBlacklistStore.addTemporary(
            AssetBlacklistEntry(
                id = temporaryAssetId,
                name = "Temporary Derender",
                type = AssetBlacklistType.OBJECT,
                regionName = "Sandbox",
                timestampMs = 1_700_000_000_001L,
            ),
        )
        return pinnedId to permanentAssetId
    }

    private fun assertAccountFlowsCleared(host: ViewerHost) {
        assertTrue("pinnedOutfitIds must be cleared", host.pinnedOutfitIds.value.isEmpty())
        assertEquals("aoProfile must reset to default", AoProfile(), host.aoProfile.value)
        assertEquals("aoRuntime must reset to default", AoRuntimeState(), host.aoRuntime.value)
        assertTrue(
            "permanent blacklist entries must be cleared",
            host.assetBlacklist.value.permanentEntries.isEmpty(),
        )
        assertTrue(
            "temporary blacklist entries must be cleared",
            host.assetBlacklist.value.temporaryEntries.isEmpty(),
        )
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun switchActiveGridCacheReloadsTeleportHistoryAndClearsAccountFlowsOnGridChange() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            val agniEntry = TeleportHistoryEntry(
                regionName = "AgniHub",
                regionHandle = 111L,
                x = 128f,
                y = 128f,
                z = 25f,
                timestampMs = 1_700_000_000_100L,
            )
            val osgridEntry = TeleportHistoryEntry(
                regionName = "OsgridPlaza",
                regionHandle = 222L,
                x = 64f,
                y = 64f,
                z = 30f,
                timestampMs = 1_700_000_000_200L,
            )
            host.prefs.saveRecentTeleportLocations(Grid.AGNI.key, listOf(agniEntry))
            host.prefs.saveRecentTeleportLocations(Grid.OSGRID.key, listOf(osgridEntry))

            switchOnIoBlocking(host, Grid.AGNI)
            assertEquals(listOf("AgniHub"), host.recentTeleportLocations.value.map { it.regionName })

            // Same-grid cache refresh with updateLindenSession = true must preserve account flows
            // while still reloading recentTeleportLocations.
            val (pinnedId, permanentAssetId) = seedPopulatedAccountFlows(host)
            switchOnIoBlocking(host, Grid.AGNI)
            assertEquals(listOf("AgniHub"), host.recentTeleportLocations.value.map { it.regionName })
            assertEquals(setOf(pinnedId), host.pinnedOutfitIds.value)
            assertTrue(host.aoProfile.value.enabled)
            assertTrue(host.aoRuntime.value.enabled)
            assertTrue(host.assetBlacklistStore.isBlacklisted(permanentAssetId))

            // Switching to a different grid must reload teleport history and clear account flows.
            switchOnIoBlocking(host, Grid.OSGRID)
            assertEquals(listOf("OsgridPlaza"), host.recentTeleportLocations.value.map { it.regionName })
            assertAccountFlowsCleared(host)
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun enterWorldReloadsTeleportHistoryAndClearsSecondLifeAccountFlows() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            val agniEntry = TeleportHistoryEntry(
                regionName = "AgniStart",
                regionHandle = 333L,
                x = 128f,
                y = 128f,
                z = 25f,
                timestampMs = 1_700_000_000_300L,
            )
            host.prefs.saveRecentTeleportLocations(Grid.AGNI.key, listOf(agniEntry))
            host.prefs.saveRecentTeleportLocations(Grid.MY_WORLD.key, emptyList())

            switchOnIoBlocking(host, Grid.AGNI)
            assertEquals(listOf("AgniStart"), host.recentTeleportLocations.value.map { it.regionName })
            val _ = seedPopulatedAccountFlows(host)

            host.enterWorld(Grid.MY_WORLD, "Explorer")
            runBlocking {
                withTimeout(10_000L) {
                    val _ = host.activeGridCacheKey.first { it == GridCacheKey.fromGrid(Grid.MY_WORLD) }
                }
            }
            awaitIdleBlocking(host)

            assertTrue(
                "enterWorld must reload recentTeleportLocations for the world grid",
                host.recentTeleportLocations.value.isEmpty(),
            )
            assertAccountFlowsCleared(host)

            // Even when already on MY_WORLD's grid key, updateLindenSession = false must still clear account flows.
            val _ = seedPopulatedAccountFlows(host)
            runBlocking {
                withTimeout(10_000L) {
                    host.switchActiveGridCache(Grid.MY_WORLD, updateLindenSession = false)
                }
            }
            assertAccountFlowsCleared(host)
        } finally {
            host.leaveWorld()
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun logoutAndDisconnectClearAccountFlowsWithoutDeletingPersistedPrefs() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            val accountKey = "agni:alice resident"
            val persistedEntry = AssetBlacklistEntry(
                id = UUID.randomUUID(),
                name = "Saved Derender",
                type = AssetBlacklistType.OBJECT,
                regionName = "Sandbox",
                timestampMs = 1_700_000_000_400L,
            )
            val persistedProfile = AoProfile(
                enabled = true,
                activeSetId = "persisted_ao",
                sets = listOf(AoSet(id = "persisted_ao", name = "Persisted AO")),
            )
            host.prefs.saveAssetBlacklist(accountKey, listOf(persistedEntry))
            host.prefs.saveAoProfile(accountKey, persistedProfile)

            // 1. Logout clears in-memory account flows while keeping persisted prefs intact.
            val _ = seedPopulatedAccountFlows(host)
            host.logout()
            runBlocking {
                withTimeout(10_000L) {
                    host.logoutJob?.join()
                }
            }
            assertAccountFlowsCleared(host)
            assertEquals(listOf(persistedEntry), host.prefs.loadAssetBlacklist(accountKey))
            assertEquals(persistedProfile, host.prefs.loadAoProfile(accountKey))

            // 2. ConnectionState.DISCONNECTED transition clears in-memory account flows and resets
            // aoRuntime to default instead of rebuilding it from a stale aoProfile.
            val stateField = host.session.javaClass.getDeclaredField("_state").apply { isAccessible = true }

            @Suppress("UNCHECKED_CAST")
            val sessionStateFlow = stateField.get(host.session) as MutableStateFlow<ConnectionState>
            sessionStateFlow.value = ConnectionState.DISCONNECTED
            sessionStateFlow.value = ConnectionState.CONNECTING
            runBlocking {
                withTimeout(10_000L) {
                    val _ = host.bugReporter.breadcrumbRevision.first {
                        host.bugReporter.recentBreadcrumbs().lastOrNull { crumb ->
                            crumb.category == "session"
                        }?.message == "Connection state -> CONNECTING"
                    }
                }
            }
            val _ = seedPopulatedAccountFlows(host)

            sessionStateFlow.value = ConnectionState.DISCONNECTED
            runBlocking {
                withTimeout(10_000L) {
                    val _ = host.aoProfile.first { !it.enabled }
                    val _ = host.pinnedOutfitIds.first { it.isEmpty() }
                    val _ = host.assetBlacklist.first { it.permanentEntries.isEmpty() && it.temporaryEntries.isEmpty() }
                }
            }

            assertAccountFlowsCleared(host)
            assertEquals(listOf(persistedEntry), host.prefs.loadAssetBlacklist(accountKey))
            assertEquals(persistedProfile, host.prefs.loadAoProfile(accountKey))
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun switchActiveGridCachePreservesCustomGridTeleportHistory() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        val customGrid = Grid(
            key = "custom-tp-history-99887766",
            label = "Custom Teleport Grid",
            loginUrl = "http://tp-history.opensim.example:8002/",
        )
        val customEntry = TeleportHistoryEntry(
            regionName = "CustomPlaza",
            regionHandle = 444L,
            x = 96f,
            y = 160f,
            z = 28f,
            timestampMs = 1_700_000_000_500L,
        )
        val agniEntry = TeleportHistoryEntry(
            regionName = "AgniMain",
            regionHandle = 555L,
            x = 128f,
            y = 128f,
            z = 25f,
            timestampMs = 1_700_000_000_600L,
        )

        val _ = host.prefs.addCustomGrid(customGrid)
        try {
            host.prefs.saveRecentTeleportLocations(Grid.AGNI.key, listOf(agniEntry))
            host.prefs.saveRecentTeleportLocations(customGrid.key, listOf(customEntry))

            switchOnIoBlocking(host, Grid.AGNI)
            assertEquals(listOf("AgniMain"), host.recentTeleportLocations.value.map { it.regionName })

            // First switch to custom grid must load saved history without double-hashing or deleting it.
            switchOnIoBlocking(host, customGrid)
            assertEquals(listOf("CustomPlaza"), host.recentTeleportLocations.value.map { it.regionName })
            assertEquals(listOf(customEntry), host.prefs.loadRecentTeleportLocations(customGrid.key))

            // Switching away and back must still preserve the custom grid's saved teleport history.
            switchOnIoBlocking(host, Grid.AGNI)
            assertEquals(listOf("AgniMain"), host.recentTeleportLocations.value.map { it.regionName })
            switchOnIoBlocking(host, customGrid)
            assertEquals(listOf("CustomPlaza"), host.recentTeleportLocations.value.map { it.regionName })
            assertEquals(listOf(customEntry), host.prefs.loadRecentTeleportLocations(customGrid.key))
        } finally {
            host.prefs.clearRecentTeleportLocations(customGrid.key)
            val _ = host.prefs.removeCustomGrid(customGrid.key)
            switchOnIoBlocking(host, Grid.AGNI)
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun clearSoundBucketAndClearAllCachesDeleteStagedOggFilesAndZeroCacheOverviewImmediately() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            host.caches.setDiskSpacePolicy(host.caches.diskSpacePolicy().copy(autoPurgeEnabled = false))
            switchOnIoBlocking(host, Grid.AGNI)

            // 1. Clear CacheBucket.SOUNDS: staged .ogg files are deleted before caches.overview() runs.
            val agniSoundStage = File(host.caches.rootDirectory(), "sound_stage").apply { mkdirs() }
            val agniOgg1 = File(agniSoundStage, "${UUID.randomUUID()}.ogg").apply { writeBytes(ByteArray(256) { 1 }) }
            val agniOgg2 = File(agniSoundStage, "${UUID.randomUUID()}.ogg").apply { writeBytes(ByteArray(128) { 2 }) }
            assertEquals(384L, host.soundController.stagedBytesUsed())

            host.clearCacheBucket(CacheBucket.SOUNDS)
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)

            assertFalse("First staged .ogg must be deleted by clearCacheBucket(SOUNDS)", agniOgg1.exists())
            assertFalse("Second staged .ogg must be deleted by clearCacheBucket(SOUNDS)", agniOgg2.exists())
            assertEquals(0L, host.soundController.stagedBytesUsed())
            assertEquals(
                "cacheOverview must report 0 bytes for SOUNDS immediately after clearCacheBucket(SOUNDS)",
                0L,
                host.cacheOverview.value.buckets.first { it.bucket == CacheBucket.SOUNDS }.bytesUsed,
            )

            // Switching grids immediately afterward must not leave orphaned .ogg files behind.
            switchOnIoBlocking(host, Grid.OSGRID)
            assertTrue(
                "AGNI sound_stage must remain empty after grid switch",
                agniSoundStage.listFiles().orEmpty().isEmpty(),
            )

            // 2. Clear active grid via clearAllCaches(): staged .ogg files are deleted and overview is zero.
            val osgridSoundStage = File(host.caches.rootDirectory(), "sound_stage").apply { mkdirs() }
            val osgridOgg = File(osgridSoundStage, "${UUID.randomUUID()}.ogg").apply { writeBytes(ByteArray(512) { 3 }) }
            assertEquals(512L, host.soundController.stagedBytesUsed())

            host.clearAllCaches()
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)

            assertFalse("Staged .ogg must be deleted by clearAllCaches()", osgridOgg.exists())
            assertEquals(0L, host.soundController.stagedBytesUsed())
            assertEquals(
                "cacheOverview must report 0 bytes for SOUNDS immediately after clearAllCaches()",
                0L,
                host.cacheOverview.value.buckets.first { it.bucket == CacheBucket.SOUNDS }.bytesUsed,
            )
        } finally {
            switchOnIoBlocking(host, Grid.AGNI)
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun startupWithExternalCachePreferenceSyncsExternalLocationOverview() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val originalPref = app.host.prefs.cacheLocationExternal
        assertNotNull("Robolectric test environment must provide externalCacheDir", app.externalCacheDir)

        app.host.prefs.cacheLocationExternal = true
        val restartedHost = ViewerHost(app = app)
        try {
            val expectedBaseRoot = File(app.externalCacheDir!!, "linkpoint_cache").absolutePath
            assertTrue(restartedHost.caches.initialOverview().externalLocation)
            assertTrue(restartedHost.caches.overview().externalLocation)
            assertTrue(restartedHost.cacheOverview.value.externalLocation)
            assertEquals(expectedBaseRoot, restartedHost.caches.baseRootDirectory().absolutePath)
        } finally {
            restartedHost.scope.cancel()
            restartedHost.sharedRenderPool.shutdown()
            restartedHost.streamingCache.release()
            app.host.prefs.cacheLocationExternal = originalPref
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun setCacheLocationExternalSamePathPreservesStreamingAndDownloadsExtraCaches() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            host.setCacheLocationExternal(false)
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)

            val activeGridRoot = host.caches.rootDirectory()
            val streamingFile = File(File(activeGridRoot, CacheBucket.STREAMING.dirName).apply { mkdirs() }, "seg.ts")
            val httpFile = File(File(activeGridRoot, "downloads_http").apply { mkdirs() }, "entry.bin")
            val coilFile = File(File(activeGridRoot, "downloads_coil").apply { mkdirs() }, "tile.bin")
            streamingFile.writeBytes("stream-bytes".toByteArray())
            httpFile.writeBytes("http-bytes".toByteArray())
            coilFile.writeBytes("coil-bytes".toByteArray())

            host.setCacheLocationExternal(false)
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)

            assertTrue(
                "Same-path toggle must succeed, got: ${host.cacheOperationState.value}",
                host.cacheOperationState.value is CacheOperationState.Succeeded,
            )
            assertTrue("Streaming cache file must survive same-path toggle", streamingFile.exists())
            assertTrue("HTTP downloads extra cache file must survive same-path toggle", httpFile.exists())
            assertTrue("Coil downloads extra cache file must survive same-path toggle", coilFile.exists())
            assertFalse(host.prefs.cacheLocationExternal)
            assertFalse(host.cacheOverview.value.externalLocation)
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun setCacheLocationExternalTargetCreationFailureLeavesAllSubsystemsOnOriginalRoot() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend
        val externalBase = requireNotNull(app.externalCacheDir) { "externalCacheDir required for test" }
        val blockingTargetFile = File(externalBase, "linkpoint_cache")

        try {
            host.setCacheLocationExternal(false)
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)

            val originalBaseRoot = host.caches.baseRootDirectory().absolutePath
            val originalGridRoot = host.caches.rootDirectory().absolutePath
            val originalSoundDir = host.soundController.currentCacheDirectory().absolutePath
            val originalStreamingRoot = host.streamingCache.currentRootDir().absolutePath

            val streamingFile = File(File(originalGridRoot, CacheBucket.STREAMING.dirName).apply { mkdirs() }, "keep.ts")
            val httpFile = File(File(originalGridRoot, "downloads_http").apply { mkdirs() }, "keep.bin")
            streamingFile.writeBytes("keep-stream".toByteArray())
            httpFile.writeBytes("keep-http".toByteArray())

            if (blockingTargetFile.exists()) {
                val _ = blockingTargetFile.deleteRecursively()
            }
            blockingTargetFile.writeText("blocks-directory-creation")

            host.setCacheLocationExternal(true)
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)

            assertTrue(
                "Target creation failure must report Failed, got: ${host.cacheOperationState.value}",
                host.cacheOperationState.value is CacheOperationState.Failed,
            )
            assertEquals(originalBaseRoot, host.caches.baseRootDirectory().absolutePath)
            assertEquals(originalGridRoot, host.caches.rootDirectory().absolutePath)
            assertFalse(host.caches.overview().externalLocation)
            assertFalse(host.cacheOverview.value.externalLocation)
            assertFalse(host.prefs.cacheLocationExternal)
            assertEquals(originalSoundDir, host.soundController.currentCacheDirectory().absolutePath)
            assertEquals(originalStreamingRoot, host.streamingCache.currentRootDir().absolutePath)
            assertTrue("Streaming cache must not be wiped when target creation fails", streamingFile.exists())
            assertTrue("Downloads extra cache must not be wiped when target creation fails", httpFile.exists())
        } finally {
            val _ = blockingTargetFile.delete()
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun setCacheLocationExternalOldRootCleanupFailureCompletesCutoverAndReportsWarning() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend
        var lockedDir: File? = null

        try {
            host.setCacheLocationExternal(false)
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)

            val oldBaseRoot = host.caches.baseRootDirectory()
            val dirToLock = File(oldBaseRoot, "locked_cleanup_dir").apply { mkdirs() }
            File(dirToLock, "pinned.dat").writeBytes("locked".toByteArray())
            assertTrue("Test requires read-only directory support", dirToLock.setWritable(false))
            lockedDir = dirToLock

            host.setCacheLocationExternal(true)
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)

            val state = host.cacheOperationState.value
            assertTrue("Partial cleanup failure must still succeed cutover, got: $state", state is CacheOperationState.Succeeded)
            val message = (state as CacheOperationState.Succeeded).message
            assertTrue(
                "Success message must include cleanup warning, got: $message",
                message.contains("Failed to remove previous cache directory"),
            )

            val expectedBaseRoot = File(requireNotNull(app.externalCacheDir), "linkpoint_cache").absolutePath
            val activeGridRoot = host.caches.rootDirectory()
            assertEquals(expectedBaseRoot, host.caches.baseRootDirectory().absolutePath)
            assertTrue(host.caches.overview().externalLocation)
            assertTrue(host.cacheOverview.value.externalLocation)
            assertTrue(host.prefs.cacheLocationExternal)
            for ((bucket, cache) in host.caches.allDiskCaches()) {
                assertEquals(
                    "Bucket ${bucket.dirName} must point to external root",
                    File(activeGridRoot, bucket.dirName).absolutePath,
                    cache.directory().absolutePath,
                )
            }
            assertEquals(
                File(activeGridRoot, "sound_stage").absolutePath,
                host.soundController.currentCacheDirectory().absolutePath,
            )
            assertEquals(activeGridRoot.absolutePath, host.streamingCache.currentRootDir().absolutePath)
        } finally {
            val _ = lockedDir?.setWritable(true)
            val _ = lockedDir?.deleteRecursively()
            host.setCacheLocationExternal(false)
            awaitCacheOperationNotRunning(host)
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun setCacheLocationExternalSwitchesStreamingAndAudioRootsBeforeDeletingOldRoot() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        var previousDeleteTreeAction: ((File) -> Boolean)? = null
        try {
            host.setCacheLocationExternal(false)
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)

            val oldBaseRoot = host.caches.baseRootDirectory()
            val oldGridRoot = host.caches.rootDirectory()
            val activeGridKey = host.caches.activeGridKey()
            val expectedExternalBaseRoot = File(requireNotNull(app.externalCacheDir), "linkpoint_cache")
            val expectedNextGridRoot = File(File(expectedExternalBaseRoot, "grids"), activeGridKey)

            File(File(oldGridRoot, CacheBucket.STREAMING.dirName).apply { mkdirs() }, "seg.ts")
                .writeBytes("stream-data".toByteArray())
            File(File(oldGridRoot, "sound_stage").apply { mkdirs() }, "staged.ogg")
                .writeBytes("ogg-data".toByteArray())

            // Remove old extra download dirs before relocation so we can assert they are never recreated in oldBaseRoot.
            val oldHttpDir = File(oldGridRoot, "downloads_http")
            val oldCoilDir = File(oldGridRoot, "downloads_coil")
            val _ = oldHttpDir.deleteRecursively()
            val _ = oldCoilDir.deleteRecursively()
            assertFalse(oldHttpDir.exists())
            assertFalse(oldCoilDir.exists())

            val deleteObserved = AtomicReference<String?>(null)
            val streamingRootDuringDelete = AtomicReference<String?>(null)
            val soundDirDuringDelete = AtomicReference<String?>(null)
            val previewPlayingDuringDelete = AtomicReference<UUID?>(null)
            val oldHttpRecreatedDuringDelete = AtomicReference<Boolean?>(null)
            val oldCoilRecreatedDuringDelete = AtomicReference<Boolean?>(null)

            previousDeleteTreeAction = host.caches.setDeleteTreeActionForTesting { target ->
                if (target.absolutePath == oldBaseRoot.absolutePath) {
                    deleteObserved.set(target.absolutePath)
                    streamingRootDuringDelete.set(host.streamingCache.currentRootDir().absolutePath)
                    soundDirDuringDelete.set(host.soundController.currentCacheDirectory().absolutePath)
                    previewPlayingDuringDelete.set(host.inventorySoundPreview.playingSoundId.value)
                    oldHttpRecreatedDuringDelete.set(oldHttpDir.exists())
                    oldCoilRecreatedDuringDelete.set(oldCoilDir.exists())
                }
                target.deleteRecursively()
            }

            host.setCacheLocationExternal(true)
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)

            val state = host.cacheOperationState.value
            assertTrue("Expected relocation to succeed, got: $state", state is CacheOperationState.Succeeded)
            assertFalse(
                "Expected clean old-root removal without warnings, got: ${(state as CacheOperationState.Succeeded).message}",
                state.message.contains("Failed to remove previous cache directory"),
            )
            assertEquals(oldBaseRoot.absolutePath, deleteObserved.get())
            assertEquals(
                "streamingCache.currentRootDir() must already point to nextGridRoot before oldBaseRoot deletion",
                expectedNextGridRoot.absolutePath,
                streamingRootDuringDelete.get(),
            )
            assertEquals(
                "soundController.currentCacheDirectory() must already point to nextGridRoot/sound_stage before oldBaseRoot deletion",
                File(expectedNextGridRoot, "sound_stage").absolutePath,
                soundDirDuringDelete.get(),
            )
            assertNull(
                "inventorySoundPreview must be stopped before oldBaseRoot deletion",
                previewPlayingDuringDelete.get(),
            )
            assertEquals(
                "downloads_http must not be recreated in oldBaseRoot during relocation",
                false,
                oldHttpRecreatedDuringDelete.get(),
            )
            assertEquals(
                "downloads_coil must not be recreated in oldBaseRoot during relocation",
                false,
                oldCoilRecreatedDuringDelete.get(),
            )
            assertFalse("oldBaseRoot should be removed cleanly", oldBaseRoot.exists())
        } finally {
            previousDeleteTreeAction?.let { original ->
                val _ = host.caches.setDeleteTreeActionForTesting(original)
            }
            host.setCacheLocationExternal(false)
            awaitCacheOperationNotRunning(host)
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun clearGltfAssetsBucketDispatchesGpuTextureInvalidation() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        val flushCalls = CopyOnWriteArrayList<Triple<Boolean, Boolean, Boolean>>()
        val engine = Proxy.newProxyInstance(
            WorldRenderEngine::class.java.classLoader,
            arrayOf(WorldRenderEngine::class.java),
        ) { _, method, args ->
            if (method.name == "invalidateGpuCaches" && args != null && args.size == 3) {
                flushCalls.add(Triple(args[0] as Boolean, args[1] as Boolean, args[2] as Boolean))
                Unit
            } else {
                when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            }
        } as WorldRenderEngine

        try {
            switchOnIoBlocking(host, Grid.AGNI)
            awaitIdleBlocking(host)
            host.registerActiveRenderEngine(engine)

            host.clearCacheBucket(CacheBucket.GLTF_ASSETS)
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)

            assertEquals(
                "clearCacheBucket(GLTF_ASSETS) must dispatch texture-only GPU cache invalidation without flushing media",
                listOf(Triple(true, false, false)),
                flushCalls.toList(),
            )

            flushCalls.clear()
            host.clearCacheBucket(CacheBucket.TEXTURES)
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)

            assertEquals(
                "clearCacheBucket(TEXTURES) must dispatch texture and media GPU cache invalidation",
                listOf(Triple(true, false, true)),
                flushCalls.toList(),
            )
        } finally {
            host.unregisterActiveRenderEngine(engine)
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun switchActiveGridCachePreservesMeteredAudioAndUntilRelogOnlyOnSameGridAutoReconnect() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        val untilRelogGroup = UUID.randomUUID()
        val indefiniteGroup = UUID.randomUUID()
        try {
            switchOnIoBlocking(host, Grid.AGNI)
            host.parcelAudio.allowPlaybackOnMeteredNetwork()
            runBlocking {
                val _ = withTimeout(5_000L) {
                    host.parcelAudio.state.first { it.meteredOverrideActive }
                }
            }
            host.silenceGroup(untilRelogGroup, GroupSilenceDuration.UNTIL_RELOG)
            host.silenceGroup(indefiniteGroup, GroupSilenceDuration.INDEFINITE)
            assertTrue(untilRelogGroup in host.groupChatSilence.value.untilRelog)
            assertTrue(indefiniteGroup in host.groupChatSilence.value.persisted)

            // Same-grid auto-reconnect cache switch must preserve both metered audio override and until-relog snooze.
            runBlocking {
                withTimeout(10_000L) {
                    host.switchActiveGridCache(Grid.AGNI, clearUntilRelogGroupSnoozes = false)
                }
            }
            assertTrue(
                "Same-grid auto-reconnect must preserve meteredAudioOverride",
                host.parcelAudio.state.value.meteredOverrideActive,
            )
            assertTrue(
                "Same-grid auto-reconnect must preserve untilRelog group snooze",
                untilRelogGroup in host.groupChatSilence.value.untilRelog,
            )
            assertTrue(
                "Same-grid auto-reconnect must preserve persisted indefinite group mute",
                indefiniteGroup in host.groupChatSilence.value.persisted,
            )

            // Default same-grid cache switch (manual relog) clears untilRelog snoozes while preserving persisted mutes.
            switchOnIoBlocking(host, Grid.AGNI)
            assertFalse(
                "Default same-grid switchActiveGridCache must clear untilRelog group snoozes",
                untilRelogGroup in host.groupChatSilence.value.untilRelog,
            )
            assertTrue(
                "Default same-grid switchActiveGridCache must keep persisted indefinite mute",
                indefiniteGroup in host.groupChatSilence.value.persisted,
            )

            // Re-enable both states and verify that an actual grid switch clears both even when
            // clearUntilRelogGroupSnoozes = false is passed.
            host.parcelAudio.allowPlaybackOnMeteredNetwork()
            runBlocking {
                val _ = withTimeout(5_000L) {
                    host.parcelAudio.state.first { it.meteredOverrideActive }
                }
            }
            host.silenceGroup(untilRelogGroup, GroupSilenceDuration.UNTIL_RELOG)
            assertTrue(untilRelogGroup in host.groupChatSilence.value.untilRelog)

            runBlocking {
                withTimeout(10_000L) {
                    host.switchActiveGridCache(Grid.OSGRID, clearUntilRelogGroupSnoozes = false)
                }
                val _ = withTimeout(5_000L) {
                    host.parcelAudio.state.first { !it.meteredOverrideActive }
                }
            }
            assertFalse(
                "Actual grid switch must clear meteredAudioOverride",
                host.parcelAudio.state.value.meteredOverrideActive,
            )
            assertTrue(
                "Actual grid switch must clear untilRelog group snoozes even when clearUntilRelogGroupSnoozes = false",
                host.groupChatSilence.value.untilRelog.isEmpty(),
            )
        } finally {
            host.unmuteGroup(untilRelogGroup)
            host.unmuteGroup(indefiniteGroup)
            host.parcelAudio.resetMeteredAudioOverride()
            switchOnIoBlocking(host, Grid.AGNI)
            host.unmuteGroup(untilRelogGroup)
            host.unmuteGroup(indefiniteGroup)
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun logoutAndCancelLoginWhileDisconnectedClearMeteredAudioOverrideAndUntilRelogSnoozes() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val groupId = UUID.randomUUID()

        try {
            assertEquals(ConnectionState.DISCONNECTED, host.session.state.value)

            // 1. Explicit logout() while already DISCONNECTED (e.g. during auto-reconnect backoff).
            host.parcelAudio.allowPlaybackOnMeteredNetwork()
            runBlocking {
                val _ = withTimeout(5_000L) {
                    host.parcelAudio.state.first { it.meteredOverrideActive }
                }
            }
            host.silenceGroup(groupId, GroupSilenceDuration.UNTIL_RELOG)
            assertTrue(groupId in host.groupChatSilence.value.untilRelog)

            host.logout()
            runBlocking {
                val _ = withTimeout(5_000L) {
                    host.parcelAudio.state.first { !it.meteredOverrideActive }
                }
            }
            assertFalse(
                "logout() while DISCONNECTED must reset meteredAudioOverride",
                host.parcelAudio.state.value.meteredOverrideActive,
            )
            assertTrue(
                "logout() while DISCONNECTED must clear untilRelog group snoozes",
                host.groupChatSilence.value.untilRelog.isEmpty(),
            )

            // 2. cancelLogin() while DISCONNECTED (e.g. user cancels an in-progress auto-reconnect).
            host.parcelAudio.allowPlaybackOnMeteredNetwork()
            runBlocking {
                val _ = withTimeout(5_000L) {
                    host.parcelAudio.state.first { it.meteredOverrideActive }
                }
            }
            host.silenceGroup(groupId, GroupSilenceDuration.UNTIL_RELOG)
            assertTrue(groupId in host.groupChatSilence.value.untilRelog)

            host.cancelLogin()
            runBlocking {
                val _ = withTimeout(5_000L) {
                    host.parcelAudio.state.first { !it.meteredOverrideActive }
                }
            }
            assertFalse(
                "cancelLogin() while DISCONNECTED must reset meteredAudioOverride",
                host.parcelAudio.state.value.meteredOverrideActive,
            )
            assertTrue(
                "cancelLogin() while DISCONNECTED must clear untilRelog group snoozes",
                host.groupChatSilence.value.untilRelog.isEmpty(),
            )
        } finally {
            host.unmuteGroup(groupId)
            host.parcelAudio.resetMeteredAudioOverride()
        }
    }

    @Suppress("UNCHECKED_CAST")
    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun disconnectHandlerPreservesMeteredAudioAndUntilRelogOnAutoReconnectAndClearsOnTerminalDisconnectAndKick() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val groupId = UUID.randomUUID()

        val stateField = host.session.javaClass.getDeclaredField("_state").apply { isAccessible = true }
        val sessionStateFlow = stateField.get(host.session) as MutableStateFlow<ConnectionState>
        val noticesField = host.session.javaClass.getDeclaredField("_notices").apply { isAccessible = true }
        val noticesFlow = noticesField.get(host.session) as MutableSharedFlow<ViewerNotice>

        val retainedGridField = ViewerHost::class.java.getDeclaredField("retainedGrid").apply { isAccessible = true }
        val retainedNameField = ViewerHost::class.java.getDeclaredField("retainedName").apply { isAccessible = true }
        val retainedSecretField = ViewerHost::class.java.getDeclaredField("retainedSecret").apply { isAccessible = true }
        val userWantsConnectedField = ViewerHost::class.java.getDeclaredField("_userWantsConnected").apply { isAccessible = true }
        val userWantsConnectedFlow = userWantsConnectedField.get(host) as MutableStateFlow<Boolean>

        val originalAutoReconnect = host.autoReconnect.value
        try {
            // 1. Transient disconnect when auto-reconnect is eligible (willAutoReconnect = true) must preserve both states.
            host.setAutoReconnect(true)
            retainedGridField.set(host, Grid.AGNI)
            retainedNameField.set(host, "Test Resident")
            retainedSecretField.set(host, "secret-pass")
            userWantsConnectedFlow.value = true

            sessionStateFlow.value = ConnectionState.CONNECTED
            host.parcelAudio.allowPlaybackOnMeteredNetwork()
            runBlocking {
                val _ = withTimeout(5_000L) {
                    host.parcelAudio.state.first { it.meteredOverrideActive }
                }
            }
            host.silenceGroup(groupId, GroupSilenceDuration.UNTIL_RELOG)
            assertTrue(groupId in host.groupChatSilence.value.untilRelog)

            sessionStateFlow.value = ConnectionState.DISCONNECTED
            runBlocking {
                val _ = withTimeout(5_000L) {
                    host.autoReconnectState.first { it !is AutoReconnectState.Idle }
                }
            }
            assertTrue(
                "Transient disconnect with willAutoReconnect = true must preserve meteredAudioOverride",
                host.parcelAudio.state.value.meteredOverrideActive,
            )
            assertTrue(
                "Transient disconnect with willAutoReconnect = true must preserve untilRelog group snooze",
                groupId in host.groupChatSilence.value.untilRelog,
            )

            // 2. Kick notice arriving even after DISCONNECTED must clear both states.
            val _ = noticesFlow.tryEmit(ViewerNotice.Disconnected("Kicked by estate manager", kicked = true))
            runBlocking {
                val _ = withTimeout(5_000L) {
                    host.parcelAudio.state.first { !it.meteredOverrideActive }
                }
                val _ = withTimeout(5_000L) {
                    host.groupChatSilence.first { it.untilRelog.isEmpty() }
                }
            }
            assertFalse(
                "Kick disconnect must reset meteredAudioOverride",
                host.parcelAudio.state.value.meteredOverrideActive,
            )
            assertTrue(
                "Kick disconnect must clear untilRelog group snoozes",
                host.groupChatSilence.value.untilRelog.isEmpty(),
            )

            // 3. Real disconnect when auto-reconnect is disabled (willAutoReconnect = false) must clear both states.
            host.setAutoReconnect(false)
            sessionStateFlow.value = ConnectionState.CONNECTED
            host.parcelAudio.allowPlaybackOnMeteredNetwork()
            runBlocking {
                val _ = withTimeout(5_000L) {
                    host.parcelAudio.state.first { it.meteredOverrideActive }
                }
            }
            host.silenceGroup(groupId, GroupSilenceDuration.UNTIL_RELOG)
            assertTrue(groupId in host.groupChatSilence.value.untilRelog)

            sessionStateFlow.value = ConnectionState.DISCONNECTED
            runBlocking {
                val _ = withTimeout(5_000L) {
                    host.parcelAudio.state.first { !it.meteredOverrideActive }
                }
                val _ = withTimeout(5_000L) {
                    host.groupChatSilence.first { it.untilRelog.isEmpty() }
                }
            }
            assertFalse(
                "Non-reconnecting disconnect must reset meteredAudioOverride",
                host.parcelAudio.state.value.meteredOverrideActive,
            )
            assertTrue(
                "Non-reconnecting disconnect must clear untilRelog group snoozes",
                host.groupChatSilence.value.untilRelog.isEmpty(),
            )
        } finally {
            host.cancelLogin()
            sessionStateFlow.value = ConnectionState.DISCONNECTED
            retainedGridField.set(host, null)
            retainedNameField.set(host, "")
            retainedSecretField.set(host, "")
            host.setAutoReconnect(originalAutoReconnect)
            host.unmuteGroup(groupId)
            host.parcelAudio.resetMeteredAudioOverride()
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun cacheClearsPurgeOutfitMetadataAndRefreshLookbookState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = ControllableWebViewBackend()
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        val agniScope = host.prefs.canonicalAccountScope(Grid.AGNI.key, "Jane Resident")
        val aditiScope = host.prefs.canonicalAccountScope(Grid.ADITI.key, "Jane Resident")
        val agniOutfitId = UUID.randomUUID()
        val aditiOutfitId = UUID.randomUUID()

        try {
            switchOnIoBlocking(host, Grid.AGNI)
            awaitIdleBlocking(host)

            host.prefs.saveCachedOutfitMetadata(
                agniScope,
                listOf(CachedOutfitMetadata(agniOutfitId, "Agni Look", 5)),
            )
            host.prefs.savePinnedOutfitIds(agniScope, setOf(agniOutfitId))
            host.prefs.saveCachedOutfitMetadata(
                aditiScope,
                listOf(CachedOutfitMetadata(aditiOutfitId, "Aditi Look", 3)),
            )
            host.prefs.savePinnedOutfitIds(aditiScope, setOf(aditiOutfitId))

            // 1. Clearing an inactive grid purges only that grid's cached outfit metadata and bumps revision.
            val beforeInactive = host.outfitThumbnailRevision.value
            host.clearGridCache(Grid.ADITI.key)
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)
            assertTrue(
                "clearGridCache(inactive) must increment outfitThumbnailRevision",
                host.outfitThumbnailRevision.value > beforeInactive,
            )
            assertTrue(
                "clearGridCache(inactive) must purge inactive grid outfit metadata",
                host.prefs.loadCachedOutfitMetadata(aditiScope).isEmpty(),
            )
            assertEquals(
                "clearGridCache(inactive) must preserve inactive grid pinned outfits",
                setOf(aditiOutfitId),
                host.prefs.loadPinnedOutfitIds(aditiScope),
            )
            assertEquals(
                "clearGridCache(inactive) must leave active grid outfit metadata intact",
                1,
                host.prefs.loadCachedOutfitMetadata(agniScope).size,
            )

            // 2. Clearing the active grid purges active grid outfit metadata and bumps revision.
            val beforeActive = host.outfitThumbnailRevision.value
            host.clearAllCaches()
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)
            assertTrue(
                "clearAllCaches() must increment outfitThumbnailRevision",
                host.outfitThumbnailRevision.value > beforeActive,
            )
            assertTrue(
                "clearAllCaches() must purge active grid outfit metadata",
                host.prefs.loadCachedOutfitMetadata(agniScope).isEmpty(),
            )
            assertEquals(
                "clearAllCaches() must preserve active grid pinned outfits",
                setOf(agniOutfitId),
                host.prefs.loadPinnedOutfitIds(agniScope),
            )

            // 3. Clearing all grid caches purges outfit metadata across all grids and bumps revision.
            host.prefs.saveCachedOutfitMetadata(
                agniScope,
                listOf(CachedOutfitMetadata(agniOutfitId, "Agni Look 2", 4)),
            )
            host.prefs.saveCachedOutfitMetadata(
                aditiScope,
                listOf(CachedOutfitMetadata(aditiOutfitId, "Aditi Look 2", 2)),
            )
            val beforeAll = host.outfitThumbnailRevision.value
            host.clearAllGridCaches()
            awaitCacheOperationNotRunning(host)
            awaitIdleBlocking(host)
            assertTrue(
                "clearAllGridCaches() must increment outfitThumbnailRevision",
                host.outfitThumbnailRevision.value > beforeAll,
            )
            assertTrue(
                "clearAllGridCaches() must purge Agni outfit metadata",
                host.prefs.loadCachedOutfitMetadata(agniScope).isEmpty(),
            )
            assertTrue(
                "clearAllGridCaches() must purge Aditi outfit metadata",
                host.prefs.loadCachedOutfitMetadata(aditiScope).isEmpty(),
            )
            assertEquals(setOf(agniOutfitId), host.prefs.loadPinnedOutfitIds(agniScope))
            assertEquals(setOf(aditiOutfitId), host.prefs.loadPinnedOutfitIds(aditiScope))
        } finally {
            host.prefs.clearCachedOutfitMetadata(agniScope)
            host.prefs.clearCachedOutfitMetadata(aditiScope)
            host.prefs.clearPinnedOutfitIds(agniScope)
            host.prefs.clearPinnedOutfitIds(aditiScope)
            host.webViewStorage.backend = originalBackend
        }
    }
}
