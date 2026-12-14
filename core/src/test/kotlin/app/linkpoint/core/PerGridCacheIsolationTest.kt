package app.linkpoint.core

import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.BackgroundAssetCacheEngine
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.CachingHttp
import app.linkpoint.core.cache.DiskSpacePolicy
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.cache.PurgeReason
import app.linkpoint.core.cache.PurgeResult
import app.linkpoint.core.login.Grid
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AnimDecoder
import app.linkpoint.core.scene.AnimFetcher
import app.linkpoint.core.scene.KeyframeAnim
import app.linkpoint.core.scene.MaterialFetcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class PerGridCacheIsolationTest {
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("linkpoint-per-grid-cache-test").toFile()
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun gridCacheKeyDerivationIsDeterministicCollisionFreeAndFilesystemSafe() {
        val safePattern = Regex("^[a-z0-9][a-z0-9_-]{0,63}$")

        // Built-in presets resolve to clean canonical keys.
        assertEquals("agni", GridCacheKey.fromGrid(Grid.AGNI))
        assertEquals("aditi", GridCacheKey.fromGrid(Grid.ADITI))
        assertEquals("osgrid", GridCacheKey.fromGrid(Grid.OSGRID))
        assertEquals("kitely", GridCacheKey.fromGrid(Grid.KITELY))
        assertEquals("local", GridCacheKey.fromGrid(Grid.LOCAL))
        assertEquals("local", GridCacheKey.fromIdentity(Grid.LEGACY_MOCK_KEY))
        assertEquals(GridCacheKey.DEFAULT, GridCacheKey.fromIdentity("", ""))

        // Equivalent normalized URIs (case, default port) map to the same key.
        val customA1 = GridCacheKey.fromIdentity("custom-a", "HTTPS://MyGrid.Example:443/login/")
        val customA2 = GridCacheKey.fromIdentity("custom-a", "https://mygrid.example/login/")
        assertEquals(customA1, customA2)

        // Distinct ports, paths, schemes, and hosts never collide.
        val port8002 = GridCacheKey.fromIdentity("custom-1", "http://opensim.example:8002/")
        val port9000 = GridCacheKey.fromIdentity("custom-2", "http://opensim.example:9000/")
        val pathOne = GridCacheKey.fromIdentity("custom-3", "http://opensim.example:8002/grid1/")
        val pathTwo = GridCacheKey.fromIdentity("custom-4", "http://opensim.example:8002/grid2/")
        val httpsScheme = GridCacheKey.fromIdentity("custom-5", "https://opensim.example:8002/")
        val queryVariant = GridCacheKey.fromIdentity("custom-6", "http://opensim.example:8002/?tenant=b")

        // Path traversal and special characters are sanitized without collapsing distinct inputs.
        val traversal1 = GridCacheKey.sanitize("../../etc/passwd")
        val traversal2 = GridCacheKey.sanitize("..\\windows\\system32")
        val specialChars = GridCacheKey.fromIdentity("my grid / v2?*", "http://odd-host.example:8002/a b/../c")

        val allKeys = listOf(
            GridCacheKey.fromGrid(Grid.AGNI),
            GridCacheKey.fromGrid(Grid.ADITI),
            GridCacheKey.fromGrid(Grid.OSGRID),
            GridCacheKey.fromGrid(Grid.KITELY),
            GridCacheKey.fromGrid(Grid.LOCAL),
            GridCacheKey.DEFAULT,
            customA1,
            port8002,
            port9000,
            pathOne,
            pathTwo,
            httpsScheme,
            queryVariant,
            traversal1,
            traversal2,
            specialChars,
        )

        assertEquals("All distinct grids must produce unique cache keys", allKeys.size, allKeys.toSet().size)
        for (key in allKeys) {
            assertTrue("Key '$key' must be filesystem-safe", safePattern.matches(key))
            assertFalse("Key '$key' must not contain '..'", ".." in key)
            assertFalse("Key '$key' must not contain '/'", '/' in key)
            assertFalse("Key '$key' must not contain '\\'", '\\' in key)
        }
    }

    @Test
    fun coldLaunchPreservesExistingPerGridCacheEntries() {
        val baseDir = File(tempRoot, "cold-launch")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val payload = ByteArray(16 * 1024) { 0x42 }

        val firstRun = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            initialGridKey = agniKey,
        )
        firstRun.textures.put("tex_cold_launch", payload)
        firstRun.sounds.put("snd_cold_launch", payload)
        assertArrayEquals(payload, firstRun.textures.get("tex_cold_launch"))
        assertArrayEquals(payload, firstRun.sounds.get("snd_cold_launch"))

        // Re-open on cold launch: existing files must survive intact (no 1L init trim wipe).
        val coldReopened = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            initialGridKey = agniKey,
        )
        assertArrayEquals("Texture cache must survive cold launch", payload, coldReopened.textures.get("tex_cold_launch"))
        assertArrayEquals("Sound cache must survive cold launch", payload, coldReopened.sounds.get("snd_cold_launch"))
        assertEquals(1, coldReopened.textures.entryCount())
        assertEquals(1, coldReopened.sounds.entryCount())
    }

    @Test
    fun diskBucketsAndCachingHttpIsolateIdenticalKeysAcrossGrids() = runBlocking {
        val baseDir = File(tempRoot, "disk-isolation")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
        val customKey = GridCacheKey.fromIdentity("custom-opensim", "http://mygrid.example:8002/")

        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            initialGridKey = agniKey,
        )

        val sharedKey = "asset_${UUID.randomUUID()}"
        val agniBytes = "agni-payload-bytes".toByteArray()
        val osgridBytes = "osgrid-payload-bytes".toByteArray()
        val customBytes = "custom-grid-payload-bytes".toByteArray()

        // Store same key on Agni across all 5 disk buckets.
        manager.textures.put(sharedKey, agniBytes)
        manager.meshesAssets.put(sharedKey, agniBytes)
        manager.gltfAssets.put(sharedKey, agniBytes)
        manager.sounds.put(sharedKey, agniBytes)
        manager.downloads.put(sharedKey, agniBytes)
        assertEquals(File(File(baseDir, AssetCacheManager.GRIDS_DIR_NAME), agniKey).absolutePath, manager.rootDirectory().absolutePath)

        // Switch to OSgrid: Agni's data must not be visible.
        assertTrue(manager.switchGrid(osgridKey))
        assertNull(manager.textures.get(sharedKey))
        assertNull(manager.meshesAssets.get(sharedKey))
        assertNull(manager.gltfAssets.get(sharedKey))
        assertNull(manager.sounds.get(sharedKey))
        assertNull(manager.downloads.get(sharedKey))

        manager.textures.put(sharedKey, osgridBytes)
        manager.meshesAssets.put(sharedKey, osgridBytes)
        manager.gltfAssets.put(sharedKey, osgridBytes)
        manager.sounds.put(sharedKey, osgridBytes)
        manager.downloads.put(sharedKey, osgridBytes)

        // Switch to Custom grid and also verify CachingHttp isolation for identical URL.
        assertTrue(manager.switchGrid(customKey))
        assertNull(manager.textures.get(sharedKey))
        manager.textures.put(sharedKey, customBytes)

        val activeResponse = AtomicReference("custom-http-tile".toByteArray())
        val httpCalls = AtomicInteger(0)
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                httpCalls.incrementAndGet()
                return HttpResponse(200, activeResponse.get())
            }

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
        }
        val cachingHttp = CachingHttp(http, manager.downloads)
        val tileUrl = "http://tiles.example/map-1-1000-1000-objects.jpg"
        assertArrayEquals("custom-http-tile".toByteArray(), cachingHttp.get(tileUrl).body)
        assertEquals(1, httpCalls.get())

        // Switch back to Agni: same tileUrl must miss OSgrid/custom cache and fetch Agni's body.
        assertTrue(manager.switchGrid(agniKey))
        activeResponse.set("agni-http-tile".toByteArray())
        assertArrayEquals("agni-http-tile".toByteArray(), cachingHttp.get(tileUrl).body)
        assertEquals(2, httpCalls.get())
        // Second call on Agni hits Agni's disk cache.
        activeResponse.set("should-not-be-fetched".toByteArray())
        assertArrayEquals("agni-http-tile".toByteArray(), cachingHttp.get(tileUrl).body)
        assertEquals(2, httpCalls.get())

        // Verify all 3 grids retained their own distinct payloads.
        assertArrayEquals(agniBytes, manager.textures.get(sharedKey))
        assertTrue(manager.switchGrid(osgridKey))
        assertArrayEquals(osgridBytes, manager.textures.get(sharedKey))
        assertTrue(manager.switchGrid(customKey))
        assertArrayEquals(customBytes, manager.textures.get(sharedKey))
        assertArrayEquals("custom-http-tile".toByteArray(), cachingHttp.get(tileUrl).body)
        assertEquals(2, httpCalls.get())
    }

    @Test
    fun assetFetchersIsolateSameUuidAcrossGridSwitches() = runBlocking {
        val baseDir = File(tempRoot, "fetcher-isolation")
        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 32L * AssetCacheManager.BYTES_PER_MIB,
            initialGridKey = GridCacheKey.fromGrid(Grid.AGNI),
        )
        val sharedId = UUID.randomUUID()
        val agniAnim = encodeAnim(duration = 1.5f)
        val localAnim = encodeAnim(duration = 4.25f)
        val agniOgg = minimalOggVorbisBytes(sampleRate = 44_100)
        val localOgg = minimalOggVorbisBytes(sampleRate = 22_050)
        val agniMatJson = """{"asset":{"version":"2.0"},"materials":[{"pbrMetallicRoughness":{"metallicFactor":0.2}}]}"""
        val localMatJson = """{"asset":{"version":"2.0"},"materials":[{"pbrMetallicRoughness":{"metallicFactor":0.8}}]}"""
        val agniMat = "{'version':'1.1','type':'GLTF 2.0','data':'$agniMatJson'}".toByteArray(Charsets.UTF_8)
        val localMat = "{'version':'1.1','type':'GLTF 2.0','data':'$localMatJson'}".toByteArray(Charsets.UTF_8)

        val activeGrid = AtomicReference("agni")
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                val isAgni = activeGrid.get() == "agni"
                val bytes = when {
                    "animation_id=" in url -> if (isAgni) agniAnim else localAnim
                    "sound_id=" in url -> if (isAgni) agniOgg else localOgg
                    "material_id=" in url -> if (isAgni) agniMat else localMat
                    else -> ByteArray(0)
                }
                return HttpResponse(200, bytes)
            }

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val animFetcher = AnimFetcher(http, scope, { "https://sim.example/asset" }, diskCache = manager.meshesAssets)
            val soundFetcher = SoundFetcher(http, scope, { "https://sim.example/asset" }, diskCache = manager.sounds)
            val matFetcher = MaterialFetcher(http, scope, { "https://sim.example/asset" }, diskCache = manager.gltfAssets)

            // Fetch on Agni.
            val a1 = animFetcher.request(sharedId)!!.await().getOrThrow()
            assertEquals(1.5f, a1.duration, 0.01f)
            soundFetcher.request(sharedId)
            withTimeout(5_000) { while (!soundFetcher.isReady(sharedId)) delay(10) }
            assertEquals(44_100, soundFetcher.peek(sharedId)!!.info.sampleRate)
            val m1 = matFetcher.request(sharedId)!!.await().getOrThrow()
            assertEquals(0.2f, m1.metallicFactor, 0.001f)

            // Switch to LocalGrid: clear in-memory fetchers + switch AssetCacheManager.
            activeGrid.set("local")
            animFetcher.clear()
            soundFetcher.clear()
            matFetcher.clear()
            assertTrue(manager.switchGrid(GridCacheKey.fromGrid(Grid.LOCAL)))

            val a2 = animFetcher.request(sharedId)!!.await().getOrThrow()
            assertEquals(4.25f, a2.duration, 0.01f)
            soundFetcher.request(sharedId)
            withTimeout(5_000) { while (!soundFetcher.isReady(sharedId)) delay(10) }
            assertEquals(22_050, soundFetcher.peek(sharedId)!!.info.sampleRate)
            val m2 = matFetcher.request(sharedId)!!.await().getOrThrow()
            assertEquals(0.8f, m2.metallicFactor, 0.001f)
            assertNotEquals(a1.duration, a2.duration)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun backgroundEngineResetPreventsPendingWritesLeakingAcrossGridSwitch() = runBlocking {
        val baseDir = File(tempRoot, "bg-switch")
        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 32L * AssetCacheManager.BYTES_PER_MIB,
            initialGridKey = GridCacheKey.fromGrid(Grid.AGNI),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = BackgroundAssetCacheEngine(
            cacheManager = manager,
            scope = scope,
            sweepIntervalMs = 60_000L,
        )
        try {
            engine.start()
            val key = "shared_gltf_key"
            val agniData = "agni-gltf-data".toByteArray()
            val osgridData = "osgrid-gltf-data".toByteArray()

            engine.cacheGltfAsset(key, agniData)
            // Reset pending writes right before switching grids so stale writes never hit OSgrid.
            engine.resetPendingWrites()
            assertTrue(manager.switchGrid(GridCacheKey.fromGrid(Grid.OSGRID)))

            // Pending reader and disk cache on OSgrid must not see Agni's data.
            assertNull(engine.getCachedGltfAsset(key))

            engine.cacheGltfAsset(key, osgridData)
            engine.flushPendingWrites()
            assertArrayEquals(osgridData, engine.getCachedGltfAsset(key))
        } finally {
            engine.stop()
            scope.cancel()
        }
    }

    @Test
    fun clearingSingleGridPreservesOtherGridsAndClearAllGridsCleansLegacyDirs() {
        val baseDir = File(tempRoot, "clear-isolation")
        // Seed a legacy un-namespaced bucket directory directly under baseDir.
        val legacyTextures = File(baseDir, CacheBucket.TEXTURES.dirName).apply { mkdirs() }
        val legacyFile = File(legacyTextures, "legacy.dat").apply { writeBytes(ByteArray(512) { 9 }) }
        assertTrue(legacyFile.exists())

        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val aditiKey = GridCacheKey.fromGrid(Grid.ADITI)
        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            initialGridKey = agniKey,
        )

        val agniPayload = ByteArray(4096) { 1 }
        val aditiPayload = ByteArray(8192) { 2 }
        manager.textures.put("k", agniPayload)
        assertTrue(manager.switchGrid(aditiKey))
        manager.textures.put("k", aditiPayload)

        // Overview should reflect both active grid bytes and combined all-grids bytes.
        val beforeClear = manager.overview()
        assertEquals(aditiKey, beforeClear.activeGridKey)
        assertEquals(8192L, beforeClear.totalBytesUsed)
        assertEquals(8192L + 4096L, beforeClear.allGridsBytesUsed)
        assertEquals(2, beforeClear.cachedGridCount)

        // Clearing active grid (Aditi) must NOT delete Agni's cache.
        manager.clearAll()
        assertNull(manager.textures.get("k"))
        assertTrue(manager.switchGrid(agniKey))
        assertArrayEquals("Agni cache must remain intact after clearing Aditi", agniPayload, manager.textures.get("k"))

        // Re-seed Aditi and verify clearGrid(aditiKey) leaves Agni intact.
        assertTrue(manager.switchGrid(aditiKey))
        manager.textures.put("k", aditiPayload)
        assertTrue(manager.switchGrid(agniKey))
        manager.clearGrid(aditiKey)
        assertArrayEquals(agniPayload, manager.textures.get("k"))
        assertTrue(manager.switchGrid(aditiKey))
        assertNull(manager.textures.get("k"))

        // Seed both grids again, then clearAllGrids() must wipe all grids AND legacy un-namespaced dirs.
        manager.textures.put("k", aditiPayload)
        assertTrue(manager.switchGrid(agniKey))
        manager.textures.put("k", agniPayload)
        manager.clearAllGrids()

        val afterClearAll = manager.overview()
        assertEquals(0L, afterClearAll.totalBytesUsed)
        assertEquals(0L, afterClearAll.allGridsBytesUsed)
        assertFalse("Legacy un-namespaced directory must be removed by clearAllGrids()", legacyTextures.exists())
        assertTrue(manager.switchGrid(aditiKey))
        assertNull(manager.textures.get("k"))
    }

    @Test
    fun switchGridWithDeferredIndexingPreservesIsolationAndIndexesTargetGrid() {
        val root = File(tempRoot, "deferred-switch-grid")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
        val agniPayload = ByteArray(1024) { 0x11 }
        val osgridPayload = ByteArray(2048) { 0x22 }

        // Seed both grids on disk in an initial session.
        val seeder = AssetCacheManager(
            initialRootDir = root,
            initialTotalLimitBytes = 64L * 1024L * 1024L,
            initialGridKey = agniKey,
        )
        seeder.textures.putImmediate("shared-key", agniPayload)
        assertTrue(seeder.switchGrid(osgridKey))
        seeder.textures.putImmediate("shared-key", osgridPayload)

        // Cold-launch with eagerScan = false on Agni (like ViewerHost).
        val manager = AssetCacheManager(
            initialRootDir = root,
            initialTotalLimitBytes = 64L * 1024L * 1024L,
            initialGridKey = agniKey,
            eagerScan = false,
        )
        assertFalse("Initial grid should defer indexing when eagerScan = false", manager.textures.isIndexed())
        assertEquals(0, manager.textures.entryCount())

        // No-op switch to the same grid must preserve deferred-indexing state.
        assertFalse(manager.switchGrid(agniKey))
        assertFalse(manager.textures.isIndexed())

        // Direct lookup before indexing still reads Agni's file from disk without leaking OSgrid.
        assertArrayEquals(agniPayload, manager.textures.get("shared-key"))

        // Switching to OSgrid indexes OSgrid's directory and isolates it from Agni.
        assertTrue(manager.switchGrid(osgridKey))
        assertTrue("switchGrid should index the target grid directory", manager.textures.isIndexed())
        assertEquals(1, manager.textures.entryCount())
        assertEquals(osgridPayload.size.toLong(), manager.textures.bytesUsed())
        assertArrayEquals(osgridPayload, manager.textures.get("shared-key"))

        // Switching back to Agni indexes Agni's untouched directory and serves Agni's payload.
        assertTrue(manager.switchGrid(agniKey))
        assertTrue(manager.textures.isIndexed())
        assertEquals(1, manager.textures.entryCount())
        assertEquals(agniPayload.size.toLong(), manager.textures.bytesUsed())
        assertArrayEquals(agniPayload, manager.textures.get("shared-key"))
    }

    @Test
    fun multiGridQuotaAutoPurgeTrimsInactiveGridsFirstDownToLowWater() {
        val baseDir = File(tempRoot, "multi-grid-quota")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val aditiKey = GridCacheKey.fromGrid(Grid.ADITI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
        val totalLimit = 100_000L // 100 KB global quota across all grids

        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = totalLimit,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 1024L,
                highWaterRatio = 0.90f,
                lowWaterRatio = 0.70f,
                maxAssetAgeMs = 0L,
                autoPurgeEnabled = true,
            ),
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
        )

        val now = 10_000_000L
        // Grid 1 (Agni - oldest inactive grid): 45 KB across textures + downloads_http + streaming
        manager.textures.putImmediate("agni_tex_1", ByteArray(20_000) { 1 }, timestampMs = now - 30_000L)
        manager.meshesAssets.putImmediate("agni_mesh_1", ByteArray(15_000) { 2 }, timestampMs = now - 25_000L)
        val agniHttpDir = File(manager.gridDirectory(agniKey), "downloads_http").apply { mkdirs() }
        val agniHttpFile = File(agniHttpDir, "tile.bin").apply {
            writeBytes(ByteArray(5_000) { 3 })
            val _ = setLastModified(now - 29_000L)
        }
        val agniStreamDir = File(manager.gridDirectory(agniKey), "streaming").apply { mkdirs() }
        val agniStreamFile = File(agniStreamDir, "seg.bin").apply {
            writeBytes(ByteArray(5_000) { 4 })
            val _ = setLastModified(now - 28_000L)
        }

        // Grid 2 (Aditi - newer inactive grid): 35 KB
        assertTrue(manager.switchGrid(aditiKey))
        manager.textures.putImmediate("aditi_tex_1", ByteArray(20_000) { 5 }, timestampMs = now - 15_000L)
        manager.meshesAssets.putImmediate("aditi_mesh_1", ByteArray(15_000) { 6 }, timestampMs = now - 10_000L)

        // Grid 3 (OSgrid - active grid): 40 KB (total across 3 grids = 120 KB > 100 KB limit)
        assertTrue(manager.switchGrid(osgridKey))
        manager.textures.putImmediate("osgrid_tex_1", ByteArray(25_000) { 7 }, timestampMs = now - 2_000L)
        manager.gltfAssets.putImmediate("osgrid_gltf_1", ByteArray(15_000) { 8 }, timestampMs = now - 1_000L)

        // Prime cached inactive summary before purge to ensure Tier 1 invalidates it.
        assertEquals(120_000L, manager.allGridsTotalBytesUsed())

        val summary = manager.autoPurgeIfNeeded(nowMs = now)
        assertEquals(PurgeReason.CACHE_HIGH_WATER, summary.reason)
        assertTrue("Expected bytes freed >= 50_000, got ${summary.bytesFreed}", summary.bytesFreed >= 50_000L)
        assertTrue(
            "Total multi-grid bytes (${manager.allGridsTotalBytesUsed()}) must drop to <= lowWater (70_000)",
            manager.allGridsTotalBytesUsed() <= 70_000L,
        )

        // Oldest inactive grid (Agni) subdirectories should be reclaimed first.
        assertFalse("Agni downloads_http file should be purged first", agniHttpFile.exists())
        assertFalse("Agni streaming file should be purged before active grid", agniStreamFile.exists())

        // Active grid (OSgrid) hot textures and glTF assets must remain completely untouched.
        assertNotNull("Active grid texture must survive", manager.textures.get("osgrid_tex_1"))
        assertNotNull("Active grid glTF must survive", manager.gltfAssets.get("osgrid_gltf_1"))
        assertEquals(40_000L, manager.overview().totalBytesUsed)
    }

    @Test
    fun lowDiskSpaceSweepReclaimsInactiveGridsAndExternalCachesBeforeActiveTexturesAndGltf() {
        val baseDir = File(tempRoot, "low-disk-tiered")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)

        val externalDownloadsBytes = AtomicLong(12_000L)
        val externalStreamingBytes = AtomicLong(10_000L)
        val reclaimerOrder = mutableListOf<CacheBucket>()

        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 512L * 1024L,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 40_000L,
                highWaterRatio = 0.90f,
                lowWaterRatio = 0.75f,
                maxAssetAgeMs = 0L,
                autoPurgeEnabled = true,
            ),
            externalBytesProvider = { bucket ->
                when (bucket) {
                    CacheBucket.DOWNLOADS -> externalDownloadsBytes.get()
                    CacheBucket.STREAMING -> externalStreamingBytes.get()
                    else -> 0L
                }
            },
            externalReclaimer = { bucket, bytesToFree ->
                reclaimerOrder.add(bucket)
                when (bucket) {
                    CacheBucket.DOWNLOADS -> {
                        val freed = minOf(externalDownloadsBytes.get(), bytesToFree)
                        externalDownloadsBytes.addAndGet(-freed)
                        PurgeResult(filesRemoved = if (freed > 0L) 1 else 0, bytesFreed = freed)
                    }

                    CacheBucket.STREAMING -> {
                        val freed = minOf(externalStreamingBytes.get(), bytesToFree)
                        externalStreamingBytes.addAndGet(-freed)
                        PurgeResult(filesRemoved = if (freed > 0L) 1 else 0, bytesFreed = freed)
                    }

                    else -> PurgeResult()
                }
            },
            // Deficit = 40_000 + (40_000 / 6 = 6_666) - 20_000 = 26_666 bytes needed.
            freeSpaceProvider = { 20_000L },
            initialGridKey = agniKey,
        )

        val now = 20_000_000L
        // Seed 10 KB in inactive grid (Agni).
        manager.textures.putImmediate("inactive_agni_tex", ByteArray(10_000) { 1 }, timestampMs = now - 10_000L)

        // Switch to OSgrid (active) and seed hot TEXTURES + GLTF_ASSETS.
        assertTrue(manager.switchGrid(osgridKey))
        manager.textures.putImmediate("active_tex", ByteArray(20_000) { 2 }, timestampMs = now - 1_000L)
        manager.gltfAssets.putImmediate("active_gltf", ByteArray(20_000) { 3 }, timestampMs = now - 500L)

        val summary = manager.autoPurgeIfNeeded(nowMs = now)
        assertEquals(PurgeReason.LOW_DISK_SPACE, summary.reason)
        // Tier 1 (10_000) + Tier 2 DOWNLOADS (12_000) + Tier 2 STREAMING (4_666) satisfies 26_666 without Tier 3!
        assertTrue("Expected at least 26_666 bytes reclaimed, got ${summary.bytesFreed}", summary.bytesFreed >= 26_666L)
        assertEquals(0L, externalDownloadsBytes.get())
        assertTrue("Streaming external cache should be partially reclaimed", externalStreamingBytes.get() < 10_000L)
        assertTrue(
            "DOWNLOADS external reclaimer must run before STREAMING",
            reclaimerOrder.indexOf(CacheBucket.DOWNLOADS) < reclaimerOrder.indexOf(CacheBucket.STREAMING),
        )

        // Active-grid TEXTURES and GLTF_ASSETS must NOT be evicted.
        assertNotNull("Active grid TEXTURES must survive when Tier 1 + Tier 2 satisfy deficit", manager.textures.get("active_tex"))
        assertNotNull("Active grid GLTF_ASSETS must survive when Tier 1 + Tier 2 satisfy deficit", manager.gltfAssets.get("active_gltf"))
    }

    @Test
    fun gridSwitchWithBackgroundSweepPreservesIsolationAndBoundsMultiGridUsage() = runBlocking {
        val baseDir = File(tempRoot, "switch-bounded")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val aditiKey = GridCacheKey.fromGrid(Grid.ADITI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
        val totalLimit = 100_000L

        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = totalLimit,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 1024L,
                highWaterRatio = 0.85f,
                lowWaterRatio = 0.70f,
                maxAssetAgeMs = 0L,
                autoPurgeEnabled = true,
            ),
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
        )

        val boundedAfterSwitch = CompletableDeferred<Long>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = BackgroundAssetCacheEngine(
            cacheManager = manager,
            scope = scope,
            sweepIntervalMs = 600_000L,
            onOverviewChanged = { ov ->
                if (ov.activeGridKey == osgridKey && ov.allGridsBytesUsed <= 70_000L) {
                    boundedAfterSwitch.complete(ov.allGridsBytesUsed)
                }
            },
        )
        try {
            engine.start()
            engine.awaitIndexed()

            val now = 30_000_000L
            // Populate Agni (30 KB) and Aditi (30 KB) + OSgrid (25 KB tex + 10 KB glTF = 35 KB) -> 95 KB > 85 KB high-water.
            manager.textures.putImmediate("shared_key", ByteArray(30_000) { 1 }, timestampMs = now - 20_000L)
            engine.resetPendingWrites()
            assertTrue(manager.switchGrid(aditiKey))
            manager.textures.putImmediate("shared_key", ByteArray(30_000) { 2 }, timestampMs = now - 10_000L)
            engine.resetPendingWrites()
            assertTrue(manager.switchGrid(osgridKey))
            manager.textures.putImmediate("shared_key", ByteArray(25_000) { 3 }, timestampMs = now - 1_000L)
            manager.gltfAssets.putImmediate("osgrid_gltf", ByteArray(10_000) { 4 }, timestampMs = now - 500L)

            // Trigger non-blocking sweep just like ViewerHost.switchActiveGridCache does.
            engine.requestSweep(force = false)
            val finalAllGridsBytes = withTimeout(10_000) {
                boundedAfterSwitch.await()
            }
            assertTrue("Multi-grid usage must stay bounded within low-water target", finalAllGridsBytes <= 70_000L)
            assertTrue("Multi-grid usage must stay within totalLimitBytes", finalAllGridsBytes <= totalLimit)

            // Active grid (OSgrid) isolated payload remains intact.
            val osgridData = manager.textures.get("shared_key")
            assertNotNull(osgridData)
            assertEquals(25_000, osgridData!!.size)
            assertEquals(3.toByte(), osgridData[0])
            assertNotNull(manager.gltfAssets.get("osgrid_gltf"))
        } finally {
            engine.stop()
            scope.cancel()
        }
    }

    private fun encodeAnim(duration: Float): ByteArray = AnimDecoder.encode(
        KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 3,
            duration = duration,
            emoteName = "",
            loopInPoint = 0f,
            loopOutPoint = duration,
            loop = false,
            easeInDuration = 0.1f,
            easeOutDuration = 0.1f,
            handPose = 0,
            joints = emptyList(),
        ),
    )

    private fun minimalOggVorbisBytes(sampleRate: Int): ByteArray {
        val vorbisId = ByteArray(30)
        vorbisId[0] = 1
        "vorbis".toByteArray(Charsets.US_ASCII).copyInto(vorbisId, 1)
        vorbisId[11] = 1
        vorbisId[12] = (sampleRate and 0xFF).toByte()
        vorbisId[13] = ((sampleRate ushr 8) and 0xFF).toByte()
        vorbisId[14] = ((sampleRate ushr 16) and 0xFF).toByte()
        vorbisId[15] = ((sampleRate ushr 24) and 0xFF).toByte()

        val out = ByteArrayOutputStream()
        out.write("OggS".toByteArray(Charsets.US_ASCII))
        out.write(0)
        out.write(0x02)
        repeat(8) { out.write(0) }
        repeat(4) { out.write(0) }
        repeat(4) { out.write(0) }
        repeat(4) { out.write(0) }
        out.write(1)
        out.write(vorbisId.size)
        out.write(vorbisId)
        return out.toByteArray()
    }
}
