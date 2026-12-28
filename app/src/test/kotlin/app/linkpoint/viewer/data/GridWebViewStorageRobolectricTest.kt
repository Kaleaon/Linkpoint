package app.linkpoint.viewer.data

import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import app.linkpoint.viewer.CacheOperationState
import app.linkpoint.viewer.TestLinkpointApp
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
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class GridWebViewStorageRobolectricTest {

    @Test
    fun attachBindsDistinctProfilesPerGridAndDefersDeleteUntilDetach() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        val manager = GridWebViewStorageManager(
            initialGridKey = Grid.AGNI.key,
            backend = backend,
            mainThreadExecutor = { it.run() },
        )

        val wvAgni = WebView(app)
        val wvOsgrid = WebView(app)

        val profileAgni = manager.attachWebView(wvAgni, GridCacheKey.fromGrid(Grid.AGNI))
        val profileOsgrid = manager.attachWebView(wvOsgrid, GridCacheKey.fromGrid(Grid.OSGRID))

        assertEquals("grid_agni", profileAgni)
        assertEquals("grid_osgrid", profileOsgrid)
        assertEquals(listOf(wvAgni to "grid_agni", wvOsgrid to "grid_osgrid"), backend.boundProfiles)
        assertEquals(1, manager.activeWebViewCount(Grid.AGNI.key))
        assertEquals(1, manager.activeWebViewCount(Grid.OSGRID.key))

        // Deleting a profile while a WebView is attached must clear its data & HTTP cache and defer deleteProfile.
        manager.deleteGridStorage(Grid.AGNI.key)
        assertEquals(listOf("grid_agni"), backend.clearedProfiles)
        assertEquals(listOf(wvAgni), backend.clearedHttpCacheViews)
        assertTrue("Profile deletion must be deferred while WebView is active", backend.deletedProfiles.isEmpty())
        assertTrue(manager.isProfilePendingDeletion(Grid.AGNI.key))

        // Once the WebView is detached, deferred deletion runs immediately while other grids stay intact.
        manager.detachWebView(wvAgni, GridCacheKey.fromGrid(Grid.AGNI))
        assertEquals(0, manager.activeWebViewCount(Grid.AGNI.key))
        assertFalse(manager.isProfilePendingDeletion(Grid.AGNI.key))
        assertEquals(listOf("grid_agni"), backend.deletedProfiles)
        assertTrue("grid_osgrid" in backend.profiles)

        manager.detachWebView(wvOsgrid, GridCacheKey.fromGrid(Grid.OSGRID))
        assertEquals(0, manager.activeWebViewCount(Grid.OSGRID.key))
    }

    @Test
    fun attachWebViewExceedingTierCapDefersEvictionWhileOldestProfileHasAttachedWebView() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        var now = 1_000L
        val manager = GridWebViewStorageManager(
            initialGridKey = Grid.AGNI.key,
            backend = backend,
            mainThreadExecutor = { it.run() },
            maxProfiles = 2,
            clockMs = { now },
        )

        val wvAgni = WebView(app)
        val wvOsgrid = WebView(app)
        val wvKitely = WebView(app)

        val _ = manager.attachWebView(wvAgni, Grid.AGNI.key) // t=1000
        now = 2_000L
        manager.onGridSwitched(Grid.OSGRID.key)
        val _ = manager.attachWebView(wvOsgrid, Grid.OSGRID.key) // t=2000
        now = 3_000L
        manager.onGridSwitched(Grid.KITELY.key)
        val _ = manager.attachWebView(wvKitely, Grid.KITELY.key) // t=3000 -> exceeds cap=2

        // grid_agni is oldest inactive, but wvAgni is still attached -> must defer deletion, not delete yet.
        assertTrue("grid_agni" in backend.clearedProfiles)
        assertTrue("grid_agni must not be deleted while WebView is attached", "grid_agni" !in backend.deletedProfiles)
        assertTrue(manager.isProfilePendingDeletion(Grid.AGNI.key))

        // Once wvAgni detaches, deferred deletion runs immediately while osgrid & kitely stay intact.
        manager.detachWebView(wvAgni, Grid.AGNI.key)
        assertTrue("grid_agni" in backend.deletedProfiles)
        assertFalse(manager.isProfilePendingDeletion(Grid.AGNI.key))
        assertTrue("grid_osgrid" in backend.profiles)
        assertTrue("grid_kitely" in backend.profiles)

        manager.detachWebView(wvOsgrid, Grid.OSGRID.key)
        manager.detachWebView(wvKitely, Grid.KITELY.key)
    }

    @Test
    fun fallbackModePurgesDefaultStorageAndActiveHttpCacheWhenGridChanges() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val backend = FakeWebViewProfileBackend(multiProfileSupported = false)
        val manager = GridWebViewStorageManager(
            initialGridKey = Grid.AGNI.key,
            backend = backend,
            mainThreadExecutor = { it.run() },
        )

        val wvAgni = WebView(app)
        val _ = manager.attachWebView(wvAgni, Grid.AGNI.key)
        assertEquals(0, backend.defaultProfileClearCount)
        assertTrue(backend.boundProfiles.isEmpty())

        // Opening a WebView for a different grid without MULTI_PROFILE purges default storage + HTTP cache.
        val wvOsgrid = WebView(app)
        val _ = manager.attachWebView(wvOsgrid, Grid.OSGRID.key)
        assertEquals(1, backend.defaultProfileClearCount)
        assertTrue(wvAgni in backend.clearedHttpCacheViews)
        assertTrue(wvOsgrid in backend.clearedHttpCacheViews)

        manager.detachWebView(wvAgni, Grid.AGNI.key)
        manager.detachWebView(wvOsgrid, Grid.OSGRID.key)
    }

    // INSTRUMENTATION_TEST: the host operations hop IO -> Dispatchers.Main ->
    // Handler(mainLooper), so the main looper must run on its own thread while this thread
    // blocks on backend signals; a paused looper would need wall-clock polling to pump it.
    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun viewerHostCacheClearAndDeleteCustomGridInvokeWebViewStorageHooks() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        val originalBackend = host.webViewStorage.backend
        host.webViewStorage.backend = backend

        try {
            val customGrid = Grid(
                key = "custom-webview-test",
                label = "Custom WebView Test Grid",
                loginUrl = "https://webview-test.example.org:8002/",
            )
            val customKey = GridCacheKey.fromGrid(customGrid)
            val customProfile = GridWebViewStorageManager.profileNameForGridKey(customKey)
            val _ = host.prefs.addCustomGrid(customGrid)
            host.customGrids.value = host.prefs.loadCustomGrids()

            backend.profiles.addAll(listOf("grid_agni", "grid_aditi", "grid_osgrid", customProfile))

            // Switch to OSGrid on IO -> multi-profile mode keeps existing profiles intact.
            val switchDone = CompletableDeferred<Unit>()
            val _ = CoroutineScope(Dispatchers.IO).launch {
                host.switchActiveGridCache(Grid.OSGRID)
                switchDone.complete(Unit)
            }
            runBlocking { withTimeout(10_000L) { switchDone.await() } }
            assertEquals(Grid.OSGRID.key, host.caches.activeGridKey())
            assertTrue(backend.deletedProfiles.isEmpty())

            // clearGridCache on an inactive grid -> clears and deletes ONLY that inactive profile.
            host.clearGridCache(Grid.ADITI.key)
            backend.changed.awaitConditionBlocking(what = "inactive aditi profile cleared and deleted") {
                "grid_aditi" in backend.clearedProfiles && "grid_aditi" in backend.deletedProfiles
            }
            val _ = runBlocking {
                withTimeout(10_000L) {
                    host.cacheOperationState.first { it !is CacheOperationState.Running }
                }
            }
            assertFalse("grid_aditi" in backend.profiles)
            assertTrue("grid_osgrid" in backend.profiles)
            assertTrue("grid_agni" in backend.profiles)
            assertTrue(customProfile in backend.profiles)
            assertEquals(0, backend.defaultProfileClearCount)

            // clearAllCaches -> clears ONLY active grid (osgrid), leaves agni and custom intact.
            host.clearAllCaches()
            backend.changed.awaitConditionBlocking(what = "osgrid profile cleared") {
                "grid_osgrid" in backend.clearedProfiles
            }
            val _ = runBlocking {
                withTimeout(10_000L) {
                    host.cacheOperationState.first { it !is CacheOperationState.Running }
                }
            }
            assertEquals(listOf("grid_aditi", "grid_osgrid"), backend.clearedProfiles)
            assertTrue("grid_agni" in backend.profiles)
            assertTrue(customProfile in backend.profiles)

            // deleteCustomGrid -> deletes removed custom grid's WebView profile.
            host.deleteCustomGrid(customGrid.key)
            backend.changed.awaitConditionBlocking(what = "custom profile deleted") {
                customProfile in backend.deletedProfiles
            }
            assertFalse(customProfile in backend.profiles)
            assertTrue("grid_agni" in backend.profiles)
            // The profile is deleted mid-operation; the coordinator stays
            // Running through the remaining store/overview cleanup, and the
            // next guarded operation (clearGridCache below) is silently
            // dropped by tryBegin if issued before it settles. Await the
            // terminal state, as after every other operation in this test.
            val _ = runBlocking {
                withTimeout(10_000L) {
                    host.cacheOperationState.first { it !is CacheOperationState.Running }
                }
            }

            // clearGridCache on an inactive grid -> deletes both its asset directory and WebView profile.
            val inactiveGridDir = host.caches.gridDirectory(Grid.ADITI.key).apply { mkdirs() }
            File(inactiveGridDir, "stale.dat").writeBytes(ByteArray(128) { 7 })
            backend.profiles.add("grid_aditi")
            val aditiDeletesBefore = backend.deletedProfiles.count { it == "grid_aditi" }
            host.clearGridCache(Grid.ADITI.key)
            backend.changed.awaitConditionBlocking(what = "aditi profile deleted by clearGridCache") {
                backend.deletedProfiles.count { it == "grid_aditi" } > aditiDeletesBefore &&
                    "grid_aditi" !in backend.profiles
            }
            val _ = runBlocking {
                withTimeout(10_000L) {
                    host.cacheOperationState.first { it !is CacheOperationState.Running }
                }
            }
            assertFalse("grid_aditi" in backend.profiles)
            assertFalse(inactiveGridDir.exists())
            assertTrue("grid_agni" in backend.profiles)

            // clearAllGridCaches -> deletes remaining grid_* profiles and wipes default storage.
            host.clearAllGridCaches()
            backend.changed.awaitConditionBlocking(what = "agni profile deleted and default storage wiped") {
                "grid_agni" in backend.deletedProfiles && backend.defaultProfileClearCount > 0
            }
            val _ = runBlocking {
                withTimeout(10_000L) {
                    host.cacheOperationState.first { it !is CacheOperationState.Running }
                }
            }
            assertFalse("grid_agni" in backend.profiles)
            assertTrue(backend.defaultProfileClearCount >= 1)
        } finally {
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun viewerHostClearGridCacheInFallbackModePreservesActiveDefaultStorageForInactiveGrid() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = FakeWebViewProfileBackend(multiProfileSupported = false)
        val originalBackend = host.webViewStorage.backend
        val originalPolicy = host.caches.diskSpacePolicy()
        host.webViewStorage.backend = backend
        // Robolectric's StorageManager/StatFs stubs report 0 free bytes, which would cause
        // backgroundCache's automatic LOW_DISK_SPACE sweep to purge inactive grids mid-test.
        host.caches.setDiskSpacePolicy(originalPolicy.copy(autoPurgeEnabled = false))

        try {
            // Populate an inactive grid's cache (aditi) and switch active grid to osgrid.
            val aditiMarkerDeferred = CompletableDeferred<File>()
            val _ = CoroutineScope(Dispatchers.IO).launch {
                // Acquire purgeLock so any startup sweep that saw autoPurgeEnabled=true has exited.
                val _ = host.caches.autoPurgeIfNeeded(forceSweep = false)
                host.switchActiveGridCache(Grid.ADITI)
                val marker = File(host.caches.rootDirectory(), "fallback-marker.bin")
                val _ = marker.parentFile?.mkdirs()
                marker.writeBytes(ByteArray(64) { 1 })
                host.switchActiveGridCache(Grid.OSGRID)
                aditiMarkerDeferred.complete(marker)
            }
            val aditiMarker = runBlocking { withTimeout(10_000L) { aditiMarkerDeferred.await() } }
            assertEquals(Grid.OSGRID.key, host.caches.activeGridKey())
            // Await the settled overview so a concurrent startup/switch background sweep
            // cannot transiently overwrite cacheOverview with a pre-switch snapshot.
            val preClearOverview = runBlocking {
                withTimeout(10_000L) {
                    host.cacheOverview.first { overview ->
                        overview.activeGridKey == Grid.OSGRID.key &&
                            overview.gridEntries.any { it.gridKey == Grid.ADITI.key && !it.isActive }
                    }
                }
            }
            assertTrue(
                "Expected inactive aditi entry in cacheOverview before clear",
                preClearOverview.gridEntries.any { it.gridKey == Grid.ADITI.key && !it.isActive },
            )

            val clearsBeforeInactiveClear = backend.defaultProfileClearCount

            // Clearing inactive grid removes its disk cache without wiping active default WebView storage.
            host.clearGridCache(Grid.ADITI.key)
            val _ = runBlocking {
                withTimeout(10_000L) {
                    host.cacheOverview.first { overview ->
                        overview.activeGridKey == Grid.OSGRID.key &&
                            overview.gridEntries.none { it.gridKey == Grid.ADITI.key } &&
                            !aditiMarker.exists()
                    }
                    host.cacheOperationState.first { it !is CacheOperationState.Running }
                }
            }
            assertFalse("Expected inactive aditi marker file to be deleted", aditiMarker.exists())
            assertEquals(clearsBeforeInactiveClear, backend.defaultProfileClearCount)

            // Clearing the active grid still purges default WebView storage.
            host.clearGridCache(Grid.OSGRID.key)
            backend.changed.awaitConditionBlocking(what = "active osgrid fallback default storage cleared") {
                backend.defaultProfileClearCount > clearsBeforeInactiveClear
            }
            val _ = runBlocking {
                withTimeout(10_000L) {
                    host.cacheOperationState.first { it !is CacheOperationState.Running }
                }
            }
            assertEquals(clearsBeforeInactiveClear + 1, backend.defaultProfileClearCount)
        } finally {
            host.caches.setDiskSpacePolicy(originalPolicy)
            host.webViewStorage.backend = originalBackend
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun viewerHostDeleteCustomGridInFallbackModePreservesActiveDefaultStorageAndRefreshesSnapshot() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = FakeWebViewProfileBackend(multiProfileSupported = false)
        val originalBackend = host.webViewStorage.backend
        val originalPolicy = host.caches.diskSpacePolicy()
        host.webViewStorage.backend = backend
        // Robolectric's StorageManager/StatFs stubs report 0 free bytes, which would cause
        // backgroundCache's automatic LOW_DISK_SPACE sweep to purge inactive grids mid-test.
        host.caches.setDiskSpacePolicy(originalPolicy.copy(autoPurgeEnabled = false))

        val webViewDir = File(app.dataDir, "app_webview")
        val webViewSampleFile = File(webViewDir, "fallback-delete-snapshot-test.bin")
        val inactiveCustomGrid = Grid(
            key = "custom-fallback-inactive",
            label = "Custom Fallback Inactive",
            loginUrl = "https://fallback-inactive.example.org:8002/",
        )
        val activeCustomGrid = Grid(
            key = "custom-fallback-active",
            label = "Custom Fallback Active",
            loginUrl = "https://fallback-active.example.org:8002/",
        )

        try {
            val inactiveKey = GridCacheKey.fromGrid(inactiveCustomGrid)
            val activeKey = GridCacheKey.fromGrid(activeCustomGrid)
            val _ = host.prefs.addCustomGrid(inactiveCustomGrid)
            val _ = host.prefs.addCustomGrid(activeCustomGrid)
            host.customGrids.value = host.prefs.loadCustomGrids()

            // Populate inactive custom grid cache and switch active grid to osgrid.
            val inactiveMarkerDeferred = CompletableDeferred<File>()
            val _ = CoroutineScope(Dispatchers.IO).launch {
                val _ = host.caches.autoPurgeIfNeeded(forceSweep = false)
                host.switchActiveGridCache(inactiveCustomGrid)
                val marker = File(host.caches.rootDirectory(), "custom-inactive-marker.bin")
                val _ = marker.parentFile?.mkdirs()
                marker.writeBytes(ByteArray(96) { 2 })
                host.switchActiveGridCache(Grid.OSGRID)
                inactiveMarkerDeferred.complete(marker)
            }
            val inactiveMarker = runBlocking { withTimeout(10_000L) { inactiveMarkerDeferred.await() } }
            assertEquals(Grid.OSGRID.key, host.caches.activeGridKey())

            // Seed real on-disk WebView bytes and a distinct stale cached snapshot value so we can
            // verify deleteCustomGrid calls refreshStorageSnapshot() before rebuilding cacheOverview.
            val _ = webViewDir.mkdirs()
            webViewSampleFile.writeBytes(ByteArray(321) { 5 })
            val expectedWebViewBytes = computeDirectorySize(webViewDir)
            val staleBytes = expectedWebViewBytes + 4096L
            host.webViewStorage.setCachedStorageBytesForTest(staleBytes)

            val clearsBeforeInactiveDelete = backend.defaultProfileClearCount
            host.deleteCustomGrid(inactiveCustomGrid.key)

            val overviewAfterInactiveDelete = runBlocking {
                withTimeout(10_000L) {
                    host.cacheOverview.first { overview ->
                        overview.activeGridKey == Grid.OSGRID.key &&
                            overview.gridEntries.none { it.gridKey == inactiveKey } &&
                            !inactiveMarker.exists() &&
                            overview.externalContributorBytes[AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES] == expectedWebViewBytes
                    }
                }
            }
            assertFalse("Expected inactive custom grid cache marker to be deleted", inactiveMarker.exists())
            assertEquals(
                "Deleting an inactive custom grid in fallback mode must not wipe active default WebView storage",
                clearsBeforeInactiveDelete,
                backend.defaultProfileClearCount,
            )
            assertEquals(
                expectedWebViewBytes,
                overviewAfterInactiveDelete.externalContributorBytes[AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES],
            )
            assertEquals(expectedWebViewBytes, host.webViewStorage.cachedStorageBytes())

            // Now switch to activeCustomGrid, update WebView bytes on disk + stale snapshot,
            // and delete the active custom grid: switching back to AGNI purges default storage once
            // without a duplicate wipe from deleteGridStorage, and cacheOverview refreshes WebView bytes.
            val activeSwitchDone = CompletableDeferred<Unit>()
            val _ = CoroutineScope(Dispatchers.IO).launch {
                host.switchActiveGridCache(activeCustomGrid)
                activeSwitchDone.complete(Unit)
            }
            runBlocking { withTimeout(10_000L) { activeSwitchDone.await() } }
            assertEquals(activeKey, host.caches.activeGridKey())

            val _ = webViewSampleFile.delete()
            val expectedBytesAfterDelete = if (webViewDir.exists()) computeDirectorySize(webViewDir) else 0L
            host.webViewStorage.setCachedStorageBytesForTest(expectedBytesAfterDelete + 8192L)

            val clearsBeforeActiveDelete = backend.defaultProfileClearCount
            host.deleteCustomGrid(activeCustomGrid.key)

            val overviewAfterActiveDelete = runBlocking {
                withTimeout(10_000L) {
                    host.cacheOverview.first { overview ->
                        overview.activeGridKey == Grid.AGNI.key &&
                            overview.gridEntries.none { it.gridKey == activeKey } &&
                            overview.externalContributorBytes[AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES] == expectedBytesAfterDelete
                    }
                }
            }
            assertEquals(
                "Deleting the active custom grid in fallback mode must purge default storage once via switch to AGNI",
                clearsBeforeActiveDelete + 1,
                backend.defaultProfileClearCount,
            )
            assertEquals(
                expectedBytesAfterDelete,
                overviewAfterActiveDelete.externalContributorBytes[AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES],
            )
            assertEquals(expectedBytesAfterDelete, host.webViewStorage.cachedStorageBytes())
        } finally {
            val _ = webViewSampleFile.delete()
            val _ = host.prefs.removeCustomGrid(inactiveCustomGrid.key)
            val _ = host.prefs.removeCustomGrid(activeCustomGrid.key)
            host.customGrids.value = host.prefs.loadCustomGrids()
            host.caches.setDiskSpacePolicy(originalPolicy)
            host.webViewStorage.backend = originalBackend
        }
    }

    private fun computeDirectorySize(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    @Test
    fun refreshStorageSnapshotAttributesPerGridProfilesAndCountsEachByteOnce() {
        val fixtureJson = requireNotNull(
            javaClass.classLoader?.getResourceAsStream("webview/chromium_android_webview_pref_store.json"),
        ) {
            "Missing Chromium Android WebView pref_store test fixture"
        }.bufferedReader().use { it.readText() }

        val tempDir = File.createTempFile("wv-breakdown-", "").apply {
            val _ = delete()
            val _ = mkdirs()
        }
        try {
            val agniDir = File(tempDir, "grid_agni").apply { val _ = mkdirs() }
            File(agniDir, "Cookies").writeBytes(ByteArray(1024) { 1 })
            val osgridDir = File(tempDir, "profiles/grid_osgrid/Cache").apply { val _ = mkdirs() }
            File(osgridDir, "data").writeBytes(ByteArray(2048) { 2 })
            val aditiDir = File(tempDir, "Profile 1").apply { val _ = mkdirs() }
            File(aditiDir, "LocalStorage").writeBytes(ByteArray(512) { 3 })
            val betaDir = File(tempDir, "Profile 2/IndexedDB").apply { val _ = mkdirs() }
            File(betaDir, "db.ldb").writeBytes(ByteArray(768) { 6 })
            // Profile 3 belongs to non-Linkpoint "third_party_sdk" in the fixture and must stay shared.
            val nonGridProfileDir = File(tempDir, "Profile 3").apply { val _ = mkdirs() }
            File(nonGridProfileDir, "Cookies").writeBytes(ByteArray(384) { 7 })
            val kitelyDir = File(tempDir, "Profile 4/Cache").apply { val _ = mkdirs() }
            File(kitelyDir, "entry").writeBytes(ByteArray(256) { 8 })
            val prefStore = File(tempDir, "pref_store").apply {
                writeText(fixtureJson)
            }
            val defaultDir = File(tempDir, "Default").apply { val _ = mkdirs() }
            File(defaultDir, "Cache").writeBytes(ByteArray(4096) { 4 })
            File(tempDir, "webview_data.lock").writeBytes(ByteArray(128) { 5 })

            val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
            backend.profiles.addAll(
                listOf("grid_agni", "grid_osgrid", "grid_aditi", "grid_secondlife_beta", "grid_kitely", "grid_empty"),
            )
            val manager = GridWebViewStorageManager(
                initialGridKey = Grid.AGNI.key,
                backend = backend,
                mainThreadExecutor = { it.run() },
                webViewDataDirProvider = { tempDir },
            )

            val total = manager.refreshStorageSnapshot()
            val snapshot = manager.cachedStorageSnapshot()
            val expectedShared = 4096L + 128L + 384L + prefStore.length()
            assertEquals(1024L, snapshot.perGridBytes[Grid.AGNI.key])
            assertEquals(2048L, snapshot.perGridBytes[Grid.OSGRID.key])
            assertEquals(512L, snapshot.perGridBytes[Grid.ADITI.key])
            assertEquals(768L, snapshot.perGridBytes["secondlife_beta"])
            assertEquals(256L, snapshot.perGridBytes[Grid.KITELY.key])
            assertEquals(0L, snapshot.perGridBytes["empty"])
            assertEquals(expectedShared, snapshot.sharedBytes)
            assertEquals(expectedShared + 1024L + 2048L + 512L + 768L + 256L, total)
            assertEquals(total, snapshot.sharedBytes + snapshot.perGridBytes.values.sum())
        } finally {
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun refreshStorageSnapshotRejectsPathTraversalAndOversizedPrefStore() {
        val tempDir = File.createTempFile("wv-pref-guards-", "").apply {
            val _ = delete()
            val _ = mkdirs()
        }
        try {
            val profile1 = File(tempDir, "Profile 1").apply { val _ = mkdirs() }
            File(profile1, "Cookies").writeBytes(ByteArray(640) { 1 })
            val nested = File(tempDir, "sub/Profile 2").apply { val _ = mkdirs() }
            File(nested, "Cookies").writeBytes(ByteArray(320) { 2 })
            val prefStore = File(tempDir, "pref_store").apply {
                writeText(
                    """
                    {
                      "profile": {
                        "counter": 4,
                        "list": [
                          {"name": "grid_aditi", "path": "../outside"},
                          {"name": "grid_osgrid", "path": "sub/Profile 2"},
                          {"name": "grid_kitely", "path": "."},
                          {"name": "grid_agni", "path": ".."},
                          {"name": "grid_valid", "path": "Profile 1"}
                        ]
                      }
                    }
                    """.trimIndent(),
                )
            }

            val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
            val manager = GridWebViewStorageManager(
                initialGridKey = Grid.AGNI.key,
                backend = backend,
                mainThreadExecutor = { it.run() },
                webViewDataDirProvider = { tempDir },
            )
            val totalWithTraversal = manager.refreshStorageSnapshot()
            val snapshotWithTraversal = manager.cachedStorageSnapshot()
            assertEquals(640L, snapshotWithTraversal.perGridBytes["valid"])
            assertEquals(1, snapshotWithTraversal.perGridBytes.size)
            assertEquals(320L + prefStore.length(), snapshotWithTraversal.sharedBytes)
            assertEquals(totalWithTraversal, snapshotWithTraversal.sharedBytes + 640L)

            // Oversized pref_store (> 1 MiB) fails closed and attributes Profile 1 to shared storage.
            val oversizedPadding = "a".repeat(1024 * 1024 + 64)
            prefStore.writeText(
                """{"profile":{"list":[{"name":"grid_valid","path":"Profile 1"}]},"pad":"$oversizedPadding"}""",
            )
            val totalOversized = manager.refreshStorageSnapshot()
            val snapshotOversized = manager.cachedStorageSnapshot()
            assertTrue(snapshotOversized.perGridBytes.isEmpty())
            assertEquals(640L + 320L + prefStore.length(), snapshotOversized.sharedBytes)
            assertEquals(totalOversized, snapshotOversized.sharedBytes)
        } finally {
            val _ = tempDir.deleteRecursively()
        }
    }

    @Test
    fun refreshStorageSnapshotFallsBackToSharedWhenMultiProfileUnsupportedOrUnknownLayout() {
        val tempDir = File.createTempFile("wv-fallback-", "").apply {
            val _ = delete()
            val _ = mkdirs()
        }
        try {
            val agniDir = File(tempDir, "grid_agni").apply { val _ = mkdirs() }
            File(agniDir, "Cookies").writeBytes(ByteArray(1000) { 1 })
            val oemDir = File(tempDir, "oem_unknown_layout").apply { val _ = mkdirs() }
            File(oemDir, "blob.bin").writeBytes(ByteArray(3000) { 2 })
            val badPrefStore = File(tempDir, "pref_store").apply {
                writeText("not-valid-json{{{")
            }

            // Multi-profile unsupported: all bytes fall back into shared WebView storage.
            val unsupportedBackend = FakeWebViewProfileBackend(multiProfileSupported = false)
            val fallbackManager = GridWebViewStorageManager(
                initialGridKey = Grid.AGNI.key,
                backend = unsupportedBackend,
                mainThreadExecutor = { it.run() },
                webViewDataDirProvider = { tempDir },
            )
            val fallbackTotal = fallbackManager.refreshStorageSnapshot()
            assertTrue(fallbackManager.cachedPerGridStorageBytes().isEmpty())
            assertEquals(1000L + 3000L + badPrefStore.length(), fallbackManager.cachedSharedStorageBytes())
            assertEquals(fallbackTotal, fallbackManager.cachedSharedStorageBytes())

            // Multi-profile supported with malformed pref_store & unknown OEM dir: never throws, unmatched goes to shared.
            val supportedBackend = FakeWebViewProfileBackend(multiProfileSupported = true)
            val supportedManager = GridWebViewStorageManager(
                initialGridKey = Grid.AGNI.key,
                backend = supportedBackend,
                mainThreadExecutor = { it.run() },
                webViewDataDirProvider = { tempDir },
            )
            val supportedTotal = supportedManager.refreshStorageSnapshot()
            assertEquals(1000L, supportedManager.cachedPerGridStorageBytes()[Grid.AGNI.key])
            assertEquals(3000L + badPrefStore.length(), supportedManager.cachedSharedStorageBytes())
            assertEquals(supportedTotal, supportedManager.cachedSharedStorageBytes() + 1000L)
        } finally {
            val _ = tempDir.deleteRecursively()
        }
    }

    @LooperMode(LooperMode.Mode.INSTRUMENTATION_TEST)
    @Test
    fun viewerHostActiveClearResetsActiveTotalAndWebViewOnlyInactiveGridAppearsAndClears() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val backend = FakeWebViewProfileBackend(multiProfileSupported = true)
        val originalBackend = host.webViewStorage.backend
        val originalPolicy = host.caches.diskSpacePolicy()
        host.webViewStorage.backend = backend
        host.caches.setDiskSpacePolicy(originalPolicy.copy(autoPurgeEnabled = false))

        try {
            val activeKey = host.caches.activeGridKey()
            val inactiveKey = if (activeKey == Grid.KITELY.key) Grid.OSGRID.key else Grid.KITELY.key
            val inactiveProfile = GridWebViewStorageManager.profileNameForGridKey(inactiveKey)
            val activeProfile = GridWebViewStorageManager.profileNameForGridKey(activeKey)

            // Populate active grid asset cache + active & inactive WebView profiles (no asset dir for inactive).
            host.caches.textures.putImmediate("active-tex", ByteArray(4096) { 9 })
            backend.profiles.addAll(listOf(activeProfile, inactiveProfile))
            host.webViewStorage.setCachedStorageSnapshotForTest(
                WebViewStorageSnapshot(
                    sharedBytes = 512L,
                    perGridBytes = mapOf(
                        activeKey to 2048L,
                        inactiveKey to 4096L,
                    ),
                ),
            )
            val preOverview = host.caches.overview()
            assertEquals(4096L + 2048L, preOverview.activeGridBytesUsed)
            assertEquals(preOverview.allGridsBytesUsed, preOverview.gridEntries.sumOf { it.bytesUsed })
            assertTrue(
                "WebView-only inactive grid must appear in gridEntries",
                preOverview.gridEntries.any { it.gridKey == inactiveKey && !it.isActive && it.bytesUsed == 4096L },
            )
            assertEquals(512L, preOverview.sharedExternalContributorBytes[AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES])

            // Clearing active grid resets active-grid bytes to 0 while keeping inactive grid profile intact.
            host.clearAllCaches()
            val _ = runBlocking {
                withTimeout(10_000L) {
                    host.cacheOperationState.first { it !is CacheOperationState.Running }
                }
            }
            val afterActiveClear = host.cacheOverview.value
            assertEquals(0L, afterActiveClear.activeGridBytesUsed)
            assertEquals(0L, afterActiveClear.gridEntries.first { it.isActive }.bytesUsed)
            assertEquals(afterActiveClear.allGridsBytesUsed, afterActiveClear.gridEntries.sumOf { it.bytesUsed })
            assertTrue(inactiveProfile in backend.profiles)

            // Clearing the WebView-only inactive grid removes its profile and row from gridEntries.
            host.clearGridCache(inactiveKey)
            backend.changed.awaitConditionBlocking(what = "inactive WebView-only grid deleted") {
                inactiveProfile !in backend.profiles
            }
            val _ = runBlocking {
                withTimeout(10_000L) {
                    host.cacheOperationState.first { it !is CacheOperationState.Running }
                }
            }
            val afterInactiveClear = host.cacheOverview.value
            assertTrue(afterInactiveClear.gridEntries.none { it.gridKey == inactiveKey })
            assertEquals(afterInactiveClear.allGridsBytesUsed, afterInactiveClear.gridEntries.sumOf { it.bytesUsed })
        } finally {
            host.caches.setDiskSpacePolicy(originalPolicy)
            host.webViewStorage.backend = originalBackend
        }
    }

    @Test
    fun webViewCallSitesBindPerGridProfileBeforeLoadUrl() {
        val uiRootRelPath = "app/src/main/kotlin/app/linkpoint/viewer/ui"
        val sharedMediaSrc = readRepoFile("$uiRootRelPath/SharedMediaSheet.kt")
        val splashSrc = readRepoFile("$uiRootRelPath/GridSplashPanel.kt")
        val placesSrc = readRepoFile("$uiRootRelPath/PlacesDrawer.kt")

        val smAttachIdx = sharedMediaSrc.indexOf("webViewStorage?.attachWebView(this, gridCacheKey)")
        val smLoadIdx = sharedMediaSrc.indexOf("loadUrl(url, headers)", startIndex = smAttachIdx.coerceAtLeast(0))
        assertTrue("SharedMediaWebViewCanvas must call attachWebView", smAttachIdx > 0)
        assertTrue("SharedMediaWebViewCanvas must call attachWebView before loadUrl", smLoadIdx > smAttachIdx)
        assertTrue(sharedMediaSrc.contains("webViewStorage?.detachWebView(wv, gridCacheKey)"))
        assertTrue(sharedMediaSrc.contains("gridCacheKey = activeGridCacheKey"))
        assertTrue(sharedMediaSrc.contains("webViewStorage = host.webViewStorage"))

        val slurlAttachIdx = splashSrc.indexOf("webViewStorage?.attachWebView(this, gridCacheKey)")
        val slurlLoadIdx = splashSrc.indexOf("webView.loadUrl(url, headers)")
        assertTrue("SlurlWebView must call attachWebView", slurlAttachIdx > 0)
        assertTrue("SlurlWebView must call attachWebView before loadUrl", slurlLoadIdx > slurlAttachIdx)
        assertTrue(splashSrc.contains("gridCacheKey = GridCacheKey.fromGrid(grid)"))
        assertTrue(splashSrc.contains("webViewStorage = host.webViewStorage"))

        assertTrue(placesSrc.contains("gridCacheKey = GridCacheKey.fromGrid(activeGrid)"))
        assertTrue(placesSrc.contains("webViewStorage = host.webViewStorage"))

        val expectedWebViewCallSiteFiles = setOf(
            "GridSplashPanel.kt",
            "PlacesDrawer.kt",
            "SharedMediaSheet.kt",
        )
        val uiDir = locateRepoDir(uiRootRelPath)
        val tripleQuote = "\"\"\""
        val commentOrStringRegex =
            Regex("""$tripleQuote[\s\S]*?$tripleQuote|"(?:\\.|[^"\\])*"|//[^\n]*|/\*[\s\S]*?\*/""")
        val webViewCallRegex = Regex("""\b(?:WebView|SlurlWebView|createWebView)\s*\(""")
        val actualWebViewCallSiteFiles = uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                val relPath = "$uiRootRelPath/${file.relativeTo(uiDir).invariantSeparatorsPath}"
                val strippedSource = commentOrStringRegex.replace(readRepoFile(relPath), "")
                webViewCallRegex.find(strippedSource) != null
            }
            .map { it.relativeTo(uiDir).invariantSeparatorsPath }
            .toSet()

        assertEquals(
            "UI files calling WebView(, SlurlWebView(, or createWebView( must match the tested per-grid profile binding allowlist",
            expectedWebViewCallSiteFiles,
            actualWebViewCallSiteFiles,
        )
    }

    private fun locateRepoDir(relPath: String): File {
        val candidates = listOf(File(relPath), File("..", relPath))
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate directory $relPath from ${File(".").absolutePath}")
    }

    private fun readRepoFile(relPath: String): String {
        val candidates = listOf(File(relPath), File("..", relPath))
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }
}
