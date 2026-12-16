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
import app.linkpoint.core.scene.AssetBlacklistEntry
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.tools.AoProfile
import app.linkpoint.core.tools.AoRuntimeState
import app.linkpoint.core.tools.AoSet
import app.linkpoint.viewer.data.WebViewProfileBackend
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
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
            assertAccountFlowsCleared(host)
            assertEquals(listOf(persistedEntry), host.prefs.loadAssetBlacklist(accountKey))
            assertEquals(persistedProfile, host.prefs.loadAoProfile(accountKey))

            // 2. ConnectionState.DISCONNECTED transition clears in-memory account flows and resets
            // aoRuntime to default instead of rebuilding it from a stale aoProfile.
            val stateField = host.session.javaClass.getDeclaredField("_state").apply { isAccessible = true }

            @Suppress("UNCHECKED_CAST")
            val sessionStateFlow = stateField.get(host.session) as MutableStateFlow<ConnectionState>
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
}
