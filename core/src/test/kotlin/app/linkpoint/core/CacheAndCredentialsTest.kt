package app.linkpoint.core

import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.AvatarPrefetchHooks
import app.linkpoint.core.cache.BackgroundAssetCacheEngine
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.CachingHttp
import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.cache.DiskSpacePolicy
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.cache.PurgeReason
import app.linkpoint.core.login.AccountKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AnimDecoder
import app.linkpoint.core.scene.AnimFetcher
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.KeyframeAnim
import app.linkpoint.core.scene.LlMesh
import app.linkpoint.core.scene.MaterialOverride
import app.linkpoint.core.scene.MeshFetcher
import app.linkpoint.core.scene.OverridePayload
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class CacheAndCredentialsTest {
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("linkpoint-cache-test").toFile()
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    @Test
    fun diskByteCachePersistsAndEvictsLru() {
        val dir = File(tempRoot, "lru")
        val cache = DiskByteCache(dir, initialMaxBytes = 100L)
        cache.put("k1", ByteArray(40) { 1 })
        cache.put("k2", ByteArray(40) { 2 })
        // Touch k1 so k2 becomes least-recently-used.
        assertNotNull(cache.get("k1"))
        cache.put("k3", ByteArray(40) { 3 })

        assertNull("k2 should be evicted first", cache.get("k2"))
        assertEquals(1.toByte(), cache.get("k1")?.firstOrNull())
        assertEquals(3.toByte(), cache.get("k3")?.firstOrNull())
        assertTrue(cache.bytesUsed() <= 100L)

        // Reloading from disk picks up persisted entries.
        val reopened = DiskByteCache(dir, initialMaxBytes = 100L)
        assertEquals(1.toByte(), reopened.get("k1")?.firstOrNull())
        assertEquals(3.toByte(), reopened.get("k3")?.firstOrNull())
        assertEquals(2, reopened.entryCount())
    }

    @Test
    fun assetCacheManagerScalesUpTo100GiBWithoutOverflow() {
        val manager = AssetCacheManager(File(tempRoot, "mgr"))
        manager.setTotalLimitMb(AssetCacheManager.MAX_TOTAL_CACHE_MB) // 102,400 MiB = 100 GiB

        assertEquals(AssetCacheManager.MAX_TOTAL_CACHE_BYTES, manager.totalLimitBytes())
        assertEquals(107_374_182_400L, manager.totalLimitBytes())
        assertTrue(manager.bucketLimitBytes(CacheBucket.TEXTURES) > Int.MAX_VALUE.toLong())
        assertTrue(manager.bucketLimitBytes(CacheBucket.STREAMING) > Int.MAX_VALUE.toLong())
        assertTrue(manager.bucketLimitBytes(CacheBucket.SOUNDS) > Int.MAX_VALUE.toLong())
        assertTrue(manager.bucketLimitBytes(CacheBucket.MESHES_ASSETS) > Int.MAX_VALUE.toLong())
        assertTrue(manager.bucketLimitBytes(CacheBucket.GLTF_ASSETS) > Int.MAX_VALUE.toLong())
        assertTrue(manager.bucketLimitBytes(CacheBucket.DOWNLOADS) > Int.MAX_VALUE.toLong())

        val sumLimits = CacheBucket.entries.sumOf { manager.bucketLimitBytes(it) }
        assertEquals(manager.totalLimitBytes().toDouble(), sumLimits.toDouble(), 1024.0)
        assertEquals("100 GB", AssetCacheManager.formatMbBudget(AssetCacheManager.MAX_TOTAL_CACHE_MB, Locale.US))
    }

    @Test
    fun disablingBucketReallocatesBudgetAndClearResetsStats() {
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "rebalance"),
            initialTotalLimitBytes = 1000L * 1024L * 1024L,
        )
        manager.sounds.put("s1", ByteArray(4096) { 7 })
        assertTrue(manager.sounds.bytesUsed() > 0L)

        val beforeTextures = manager.bucketLimitBytes(CacheBucket.TEXTURES)
        manager.setBucketEnabled(CacheBucket.STREAMING, false)
        assertEquals(0L, manager.bucketLimitBytes(CacheBucket.STREAMING))
        assertTrue(manager.bucketLimitBytes(CacheBucket.TEXTURES) > beforeTextures)

        manager.clearBucket(CacheBucket.SOUNDS)
        assertEquals(0L, manager.sounds.bytesUsed())
        assertEquals(0, manager.sounds.entryCount())
    }

    @Test
    fun soundFetcherServesCachedOggFromDiskWithoutRepeatHttp() = runBlocking {
        val oggBytes = minimalOggVorbisBytes()
        val calls = AtomicInteger(0)
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                calls.incrementAndGet()
                return HttpResponse(200, oggBytes)
            }

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = HttpResponse(404, ByteArray(0))
        }

        val disk = DiskByteCache(File(tempRoot, "sounds"), 8L * 1024L * 1024L)
        val soundId = UUID.randomUUID()

        val scope1 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher1 = SoundFetcher(http, scope1, { "https://grid.example/asset" }, diskCache = disk)
            fetcher1.request(soundId)
            // fetch() joins the in-flight download request() started and suspends on
            // its result Deferred: completion itself is the wakeup, not an isReady
            // poll. Same 5_000ms guard, now labelled with fetcher.failure(id).
            try {
                val _ = withTimeout(5_000L) { fetcher1.fetch(soundId).getOrThrow() }
            } catch (e: TimeoutCancellationException) {
                throw AssertionError(
                    "first sound fetch did not complete for $soundId (failure=${fetcher1.failure(soundId)})",
                    e,
                )
            }
            assertEquals(1, calls.get())
        } finally {
            scope1.cancel()
        }

        val scope2 = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // Even with null capability, persisted sound is served from disk with zero HTTP calls.
            val fetcher2 = SoundFetcher(http, scope2, { null }, diskCache = disk)
            fetcher2.request(soundId)
            // Same join as above: the disk-cache load request() started is the
            // Deferred fetch() suspends on, so no isReady poll and no extra HTTP.
            try {
                val _ = withTimeout(5_000L) { fetcher2.fetch(soundId).getOrThrow() }
            } catch (e: TimeoutCancellationException) {
                throw AssertionError(
                    "disk-cached sound fetch did not complete for $soundId (failure=${fetcher2.failure(soundId)})",
                    e,
                )
            }
            assertEquals(1, calls.get())
            assertArrayEquals(oggBytes, fetcher2.peek(soundId)?.bytes)
        } finally {
            scope2.cancel()
        }
    }

    @Test
    fun animFetcherAndCachingHttpPersistAndBypassVolatileEndpoints() = runBlocking {
        val animBytes = AnimDecoder.encode(
            KeyframeAnim(
                version = 1,
                subVersion = 0,
                basePriority = 3,
                duration = 1.0f,
                emoteName = "",
                loopInPoint = 0f,
                loopOutPoint = 1.0f,
                loop = false,
                easeInDuration = 0.1f,
                easeOutDuration = 0.1f,
                handPose = 0,
                joints = emptyList(),
            ),
        )
        val calls = AtomicInteger(0)
        val http = object : Http {
            override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                calls.incrementAndGet()
                return HttpResponse(200, if ("animation_id=" in url) animBytes else "payload:$url".toByteArray())
            }

            override suspend fun post(url: String, body: ByteArray, contentType: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
                calls.incrementAndGet()
                return HttpResponse(200, "posted".toByteArray())
            }
        }

        val assetDisk = DiskByteCache(File(tempRoot, "assets"), 1024L * 1024L)
        val downloadDisk = DiskByteCache(File(tempRoot, "downloads"), 1024L * 1024L)
        val animId = UUID.randomUUID()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val f1 = AnimFetcher(http, scope, { "https://grid.example/asset" }, diskCache = assetDisk)
            assertTrue(f1.request(animId)!!.await().isSuccess)
            assertEquals(1, calls.get())

            val f2 = AnimFetcher(http, scope, { null }, diskCache = assetDisk)
            assertTrue(f2.request(animId)!!.await().isSuccess)
            assertEquals(1, calls.get())
        } finally {
            scope.cancel()
        }

        val cachingHttp = CachingHttp(http, downloadDisk)
        val r1 = cachingHttp.get("https://map.secondlife.com/map-1-1000-1000-objects.jpg")
        val r2 = cachingHttp.get("https://map.secondlife.com/map-1-1000-1000-objects.jpg")
        assertArrayEquals(r1.body, r2.body)
        assertEquals(2, calls.get()) // +1 GET cached on 2nd call

        // Volatile / stateful endpoints bypass cache cleanly.
        cachingHttp.get("https://sim.example/cap/ExtEnvironment")
        cachingHttp.get("https://sim.example/cap/ExtEnvironment")
        assertEquals(4, calls.get())
    }

    @Test
    fun passwordStorageKeysScopeCustomGridsAndMatchMfaRules() {
        val agni = AccountKey.passwordStorageKey(Grid.AGNI.key, "Test.Resident")
        val agniAlt = AccountKey.passwordStorageKey(Grid.AGNI.key, "test resident")
        assertEquals(agni, agniAlt)
        assertTrue(agni.startsWith(AccountKey.PASSWORD_KEY_PREFIX))

        val customPrefix = AccountKey.passwordCustomPrefix("custom-mygrid")
        val customKey = AccountKey.passwordStorageKey("custom-mygrid", "Alice")
        assertTrue(customKey.startsWith(customPrefix))
        assertNotEquals(agni, customKey)
    }

    @Test
    fun autoPurgeReclaimsOldestAssetsOnLowDiskSpacePreservingAvatarGltf() {
        val simulatedFreeBytes = AtomicLong(10L * 1024L) // 10 KiB free (below 24 KiB threshold)
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "low-disk"),
            initialTotalLimitBytes = 512L * 1024L,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 24L * 1024L, // needs at least 14 KiB reclaimed
                highWaterRatio = 0.90f,
                lowWaterRatio = 0.75f,
                maxAssetAgeMs = 0L,
                autoPurgeEnabled = true,
            ),
            freeSpaceProvider = { simulatedFreeBytes.get() },
        )
        val now = 1_000_000L
        // Populate low-priority buckets (DOWNLOADS, SOUNDS) and high-priority avatar GLTF_ASSETS.
        // Deficit is 24 KiB + 4 KiB safety headroom - 10 KiB free = 18 KiB, satisfied by DOWNLOADS + SOUNDS.
        manager.downloads.put("dl_old", ByteArray(10 * 1024) { 1 }, timestampMs = now - 5_000L)
        manager.sounds.put("snd_old", ByteArray(10 * 1024) { 2 }, timestampMs = now - 4_000L)
        manager.gltfAssets.put("avatar_pbr_gltf", ByteArray(8 * 1024) { 3 }, timestampMs = now - 1_000L)

        assertTrue("Expected low disk pressure before purge", manager.overview().diskPressureActive)

        val summary = manager.autoPurgeIfNeeded(nowMs = now)
        assertEquals(PurgeReason.LOW_DISK_SPACE, summary.reason)
        assertFalse("Expected disk pressure relieved after reclaiming >= deficit", summary.diskPressureActive)
        assertTrue("Expected at least 18 KiB freed, got ${summary.bytesFreed}", summary.bytesFreed >= 18L * 1024L)
        assertNull("Old download should be evicted first", manager.downloads.get("dl_old"))
        assertNull("Old sound should be evicted second", manager.sounds.get("snd_old"))
        assertNotNull("Avatar glTF asset should survive low-disk purge when lower buckets satisfy deficit", manager.gltfAssets.get("avatar_pbr_gltf"))

        val overview = manager.overview()
        assertTrue(overview.totalAutoPurgedFiles >= 2)
        assertTrue(overview.totalAutoPurgedBytes >= 20L * 1024L)
        assertEquals(PurgeReason.LOW_DISK_SPACE, overview.lastPurgeReason)
    }

    @Test
    fun autoPurgeEnforcesHighWaterAndStaleAgeThresholds() {
        val now = 10_000_000L
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "thresholds"),
            initialTotalLimitBytes = 100_000L,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 1024L,
                highWaterRatio = 0.80f,
                lowWaterRatio = 0.50f,
                maxAssetAgeMs = 60_000L, // 60 s stale cutoff
                autoPurgeEnabled = true,
            ),
            freeSpaceProvider = { 500L * 1024L * 1024L },
        )
        // Stale entry older than 60s should be removed first.
        manager.meshesAssets.put("stale_mesh", ByteArray(4_000) { 4 }, timestampMs = now - 120_000L)
        manager.meshesAssets.put("fresh_mesh", ByteArray(4_000) { 5 }, timestampMs = now - 5_000L)

        val staleSummary = manager.autoPurgeIfNeeded(nowMs = now)
        assertEquals(PurgeReason.STALE_AGE, staleSummary.reason)
        assertNull(manager.meshesAssets.get("stale_mesh"))
        assertNotNull(manager.meshesAssets.get("fresh_mesh"))

        // Now fill across multiple buckets to cross 80% high-water mark (> 80 KB of 100 KB).
        manager.setBucketEnabled(CacheBucket.STREAMING, false) // give all 100 KB to disk buckets
        manager.textures.put("t1", ByteArray(15_000) { 1 }, timestampMs = now - 2_000L)
        manager.textures.put("t2", ByteArray(15_000) { 2 }, timestampMs = now - 1_500L)
        manager.meshesAssets.put("m1", ByteArray(20_500) { 3 }, timestampMs = now - 1_000L)
        manager.gltfAssets.put("g1", ByteArray(15_000) { 4 }, timestampMs = now - 900L)
        manager.sounds.put("s1", ByteArray(10_000) { 5 }, timestampMs = now - 800L)
        manager.downloads.put("d1", ByteArray(2_500) { 6 }, timestampMs = now - 700L)
        // Add one more to exceed 80 KB total used
        manager.textures.put("t3", ByteArray(6_000) { 7 }, timestampMs = now - 600L)
        assertTrue("Expected > 80 KB used before high-water purge", manager.overview().totalBytesUsed > 80_000L)

        val highWaterSummary = manager.autoPurgeIfNeeded(nowMs = now)
        assertEquals(PurgeReason.CACHE_HIGH_WATER, highWaterSummary.reason)
        assertTrue("Expected cache trimmed down toward low-water target", manager.overview().totalBytesUsed <= 60_000L)
        // Avatar glTF bucket should still be intact because DOWNLOADS/SOUNDS/MESHES were trimmed first.
        assertNotNull(manager.gltfAssets.get("g1"))
    }

    @Test
    fun backgroundEngineWritesBehindGltfAndPrefetchesAvatarAssets() = runBlocking {
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "bg-engine"),
            initialTotalLimitBytes = 16L * 1024L * 1024L,
            freeSpaceProvider = { 2L * 1024L * 1024L * 1024L },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = BackgroundAssetCacheEngine(
            cacheManager = manager,
            scope = scope,
            sweepIntervalMs = 60_000L,
        )
        try {
            engine.start()

            // Async write-behind for glTF asset: immediately readable via pending buffer, then flushed to disk.
            val glbPayload = "glTF\u0002\u0000\u0000\u0000mock-glb-payload".toByteArray()
            val key = BackgroundAssetCacheEngine.contentHashKey(glbPayload, salt = "unit-test")
            engine.cacheGltfAsset(key, glbPayload)
            assertArrayEquals(glbPayload, engine.getCachedGltfAsset(key))

            engine.flushPendingWrites()
            assertTrue(engine.telemetry.value.completedWrites >= 1L)
            assertTrue(engine.telemetry.value.gltfAssetsCached >= 1L)
            assertEquals(1, manager.gltfAssets.entryCount())
            assertArrayEquals(glbPayload, engine.getCachedGltfAsset(key))

            // Verify avatar asset prefetcher prioritizes own avatar, warms glTF PBR + meshes + textures, and skips HUDs.
            val store = SceneStore()
            val selfId = UUID.randomUUID()
            val nearbyId = UUID.randomUUID()
            val selfMeshId = UUID.randomUUID()
            val selfMatId = UUID.randomUUID()
            val pbrBaseColorTex = UUID.randomUUID()
            val nearbyMeshId = UUID.randomUUID()
            val nearbySculptId = UUID.randomUUID()
            val hudMeshId = UUID.randomUUID()
            val selfHeadBaked = UUID.randomUUID()

            store.putForTest(
                SimObject(
                    localId = 1L,
                    fullId = selfId,
                    pcode = PCode.AVATAR,
                    position = Vec3(10f, 10f, 20f),
                    textures = TextureEntry(
                        default = FaceAppearance(
                            textureId = FaceAppearance.BLANK_ID,
                            color = floatArrayOf(1f, 1f, 1f, 1f),
                            repeatU = 1f,
                            repeatV = 1f,
                            glow = 0f,
                        ),
                        faces = mapOf(
                            AvatarTextureSlots.HEAD_BAKED to FaceAppearance(
                                textureId = selfHeadBaked,
                                color = floatArrayOf(1f, 1f, 1f, 1f),
                                repeatU = 1f,
                                repeatV = 1f,
                                glow = 0f,
                            ),
                        ),
                    ),
                ),
            )
            store.putForTest(
                SimObject(
                    localId = 2L,
                    fullId = nearbyId,
                    pcode = PCode.AVATAR,
                    position = Vec3(15f, 10f, 20f),
                ),
            )
            // Body attachment on self with rigged mesh + glTF PBR material
            store.putForTest(
                SimObject(
                    localId = 10L,
                    fullId = UUID.randomUUID(),
                    parentId = 1L,
                    attachmentPoint = 1, // CHEST (body)
                    sculpt = SculptInfo(selfMeshId, 5),
                    materialIds = listOf(selfMatId),
                ),
            )
            // HUD attachment on self — must NOT be prefetched as a body attachment
            store.putForTest(
                SimObject(
                    localId = 11L,
                    fullId = UUID.randomUUID(),
                    parentId = 1L,
                    attachmentPoint = 35, // HUD_CENTER
                    sculpt = SculptInfo(hudMeshId, 5),
                ),
            )
            // Body attachments on nearby avatar: one mesh, one sculpt
            store.putForTest(
                SimObject(
                    localId = 20L,
                    fullId = UUID.randomUUID(),
                    parentId = 2L,
                    attachmentPoint = 2, // HEAD
                    sculpt = SculptInfo(nearbyMeshId, 5),
                ),
            )
            store.putForTest(
                SimObject(
                    localId = 21L,
                    fullId = UUID.randomUUID(),
                    parentId = 2L,
                    attachmentPoint = 4, // LEFT_HAND
                    sculpt = SculptInfo(nearbySculptId, 1),
                ),
            )

            val requestedMeshes = mutableListOf<UUID>()
            val requestedMaterials = mutableListOf<UUID>()
            val requestedTextures = mutableListOf<UUID>()
            val requestedSculpts = mutableListOf<UUID>()
            val parsedMat = GltfMaterial(textures = mapOf(TextureSlot.BASE_COLOR to pbrBaseColorTex))

            val count = engine.prefetchAvatarAssets(
                scene = store,
                selfId = selfId,
                hooks = AvatarPrefetchHooks(
                    requestMesh = { requestedMeshes += it },
                    requestMaterial = { requestedMaterials += it },
                    peekMaterial = { if (it == selfMatId) parsedMat else null },
                    requestTexture = { requestedTextures += it },
                    requestSculpt = { requestedSculpts += it },
                ),
            )

            assertTrue(count >= 6)
            assertEquals("Own avatar mesh should be requested before nearby avatar mesh", listOf(selfMeshId, nearbyMeshId), requestedMeshes)
            assertFalse("HUD mesh should not be prefetched", hudMeshId in requestedMeshes)
            assertEquals(listOf(selfMatId), requestedMaterials)
            assertTrue("Baked head texture should be prefetched", selfHeadBaked in requestedTextures)
            assertTrue("glTF PBR base-color texture should be prefetched", pbrBaseColorTex in requestedTextures)
            assertEquals(listOf(nearbySculptId), requestedSculpts)
            assertTrue(engine.telemetry.value.avatarAssetsPrefetched >= count.toLong())
        } finally {
            engine.stop()
            scope.cancel()
        }
    }

    @Test
    fun prefetchAvatarAssetsHandlesMultiPrimLinksetsCapZeroAndDenseWorldPrims() {
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "prefetch-indexed"),
            initialTotalLimitBytes = 64L * 1024L * 1024L,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val engine = BackgroundAssetCacheEngine(
            cacheManager = manager,
            scope = scope,
            ioDispatcher = Dispatchers.IO,
        )
        try {
            val selfId = UUID.randomUUID()
            val nearId = UUID.randomUUID()
            val farId = UUID.randomUUID()
            val selfRootMesh = UUID.randomUUID()
            val selfChildMesh = UUID.randomUUID()
            val selfGrandchildSculpt = UUID.randomUUID()
            val hudRootMesh = UUID.randomUUID()
            val hudChildMesh = UUID.randomUUID()
            val nearRootMesh = UUID.randomUUID()
            val nearChildMesh = UUID.randomUUID()
            val farRootMesh = UUID.randomUUID()

            fun populateAvatarsAndAttachments(store: SceneStore) {
                store.putForTest(
                    SimObject(
                        localId = 1L,
                        fullId = selfId,
                        pcode = PCode.AVATAR,
                        position = Vec3(100f, 100f, 25f),
                    ),
                )
                store.putForTest(
                    SimObject(
                        localId = 2L,
                        fullId = nearId,
                        pcode = PCode.AVATAR,
                        position = Vec3(105f, 100f, 25f),
                    ),
                )
                store.putForTest(
                    SimObject(
                        localId = 3L,
                        fullId = farId,
                        pcode = PCode.AVATAR,
                        position = Vec3(180f, 100f, 25f),
                    ),
                )
                // Multi-prim body attachment linkset on self (root -> child -> grandchild)
                store.putForTest(
                    SimObject(
                        localId = 10L,
                        fullId = UUID.randomUUID(),
                        parentId = 1L,
                        attachmentPoint = 1, // CHEST
                        sculpt = SculptInfo(selfRootMesh, 5),
                    ),
                )
                store.putForTest(
                    SimObject(
                        localId = 11L,
                        fullId = UUID.randomUUID(),
                        parentId = 10L,
                        sculpt = SculptInfo(selfChildMesh, 5),
                    ),
                )
                store.putForTest(
                    SimObject(
                        localId = 12L,
                        fullId = UUID.randomUUID(),
                        parentId = 11L,
                        sculpt = SculptInfo(selfGrandchildSculpt, 1),
                    ),
                )
                // Multi-prim HUD attachment on self — root and linked child must be excluded
                store.putForTest(
                    SimObject(
                        localId = 20L,
                        fullId = UUID.randomUUID(),
                        parentId = 1L,
                        attachmentPoint = 35, // HUD_CENTER
                        sculpt = SculptInfo(hudRootMesh, 5),
                    ),
                )
                store.putForTest(
                    SimObject(
                        localId = 21L,
                        fullId = UUID.randomUUID(),
                        parentId = 20L,
                        sculpt = SculptInfo(hudChildMesh, 5),
                    ),
                )
                // Multi-prim body attachment on near avatar
                store.putForTest(
                    SimObject(
                        localId = 30L,
                        fullId = UUID.randomUUID(),
                        parentId = 2L,
                        attachmentPoint = 2, // HEAD
                        sculpt = SculptInfo(nearRootMesh, 5),
                    ),
                )
                store.putForTest(
                    SimObject(
                        localId = 31L,
                        fullId = UUID.randomUUID(),
                        parentId = 30L,
                        sculpt = SculptInfo(nearChildMesh, 5),
                    ),
                )
                // Body attachment on far avatar (beyond maxAvatars = 2)
                store.putForTest(
                    SimObject(
                        localId = 40L,
                        fullId = UUID.randomUUID(),
                        parentId = 3L,
                        attachmentPoint = 2, // HEAD
                        sculpt = SculptInfo(farRootMesh, 5),
                    ),
                )
            }

            val sparseStore = SceneStore()
            populateAvatarsAndAttachments(sparseStore)

            val denseStore = SceneStore()
            populateAvatarsAndAttachments(denseStore)
            for (i in 0 until 2_500) {
                denseStore.putForTest(
                    SimObject(
                        localId = 10_000L + i,
                        fullId = UUID(0xCAFE_0000L, i.toLong()),
                        position = Vec3((i % 250).toFloat(), ((i / 250) % 250).toFloat(), 25f),
                        sculpt = SculptInfo(UUID(0xBEEF_0000L, i.toLong()), 5),
                    ),
                )
            }

            // maxAvatars == 0 and negative values must return 0 immediately without calling hooks.
            var hookInvocations = 0
            val zeroHooks = AvatarPrefetchHooks(
                requestMesh = { hookInvocations++ },
                requestMaterial = { hookInvocations++ },
                requestTexture = { hookInvocations++ },
                requestSculpt = { hookInvocations++ },
                requestAnim = { hookInvocations++ },
            )
            assertEquals(0, engine.prefetchAvatarAssets(denseStore, selfId, zeroHooks, maxAvatars = 0))
            assertEquals(0, engine.prefetchAvatarAssets(denseStore, selfId, zeroHooks, maxAvatars = -3))
            assertEquals(0, hookInvocations)

            // Empty / avatar-less scene must also return 0.
            val worldOnlyStore = SceneStore()
            worldOnlyStore.putForTest(
                SimObject(
                    localId = 500L,
                    fullId = UUID.randomUUID(),
                    sculpt = SculptInfo(UUID.randomUUID(), 5),
                ),
            )
            assertEquals(0, engine.prefetchAvatarAssets(worldOnlyStore, selfId, zeroHooks, maxAvatars = 8))
            assertEquals(0, hookInvocations)

            fun collectAssets(store: SceneStore): Triple<Int, Set<UUID>, Set<UUID>> {
                val meshes = LinkedHashSet<UUID>()
                val sculpts = LinkedHashSet<UUID>()
                val count = engine.prefetchAvatarAssets(
                    scene = store,
                    selfId = selfId,
                    hooks = AvatarPrefetchHooks(
                        requestMesh = { val _ = meshes.add(it) },
                        requestSculpt = { val _ = sculpts.add(it) },
                    ),
                    maxAvatars = 2,
                )
                return Triple(count, meshes, sculpts)
            }

            val (sparseCount, sparseMeshes, sparseSculpts) = collectAssets(sparseStore)
            val (denseCount, denseMeshes, denseSculpts) = collectAssets(denseStore)

            assertEquals(setOf(selfRootMesh, selfChildMesh, nearRootMesh, nearChildMesh), sparseMeshes)
            assertEquals(setOf(selfGrandchildSculpt), sparseSculpts)
            assertFalse("HUD root mesh must be excluded", hudRootMesh in sparseMeshes)
            assertFalse("HUD child mesh must be excluded", hudChildMesh in sparseMeshes)
            assertFalse("Far avatar beyond maxAvatars=2 must be excluded", farRootMesh in sparseMeshes)
            assertEquals(5, sparseCount)

            assertEquals("Dense scene must produce identical request count", sparseCount, denseCount)
            assertEquals("Dense scene must produce identical mesh set", sparseMeshes, denseMeshes)
            assertEquals("Dense scene must produce identical sculpt set", sparseSculpts, denseSculpts)
        } finally {
            engine.stop()
            scope.cancel()
        }
    }

    @Test
    fun assetCacheManagerPreservesAllBucketsAcrossRestarts() {
        val root = File(tempRoot, "cross-session")
        val first = AssetCacheManager(
            initialRootDir = root,
            initialTotalLimitBytes = 64L * 1024L * 1024L,
        )
        val buckets = first.allDiskCaches()
        val expected = LinkedHashMap<Pair<CacheBucket, String>, ByteArray>()
        for ((bucket, cache) in buckets) {
            for (i in 0 until 10) {
                val key = "${bucket.dirName}_asset_$i"
                val payload = ByteArray(4096) { idx -> ((bucket.ordinal * 31 + i * 7 + idx) and 0xFF).toByte() }
                cache.putImmediate(key, payload)
                expected[bucket to key] = payload
            }
        }
        assertEquals(50, expected.size)

        // Re-instantiate AssetCacheManager on the same root directory and verify 100% survival.
        val reopened = AssetCacheManager(
            initialRootDir = root,
            initialTotalLimitBytes = 64L * 1024L * 1024L,
        )
        var survivingFiles = 0
        for ((_, cache) in reopened.allDiskCaches()) {
            assertEquals(10, cache.entryCount())
            assertEquals(10L * 4096L, cache.bytesUsed())
            survivingFiles += cache.directory().listFiles()?.count { it.isFile && it.name.endsWith(".dat") } ?: 0
        }
        assertEquals(50, survivingFiles)

        for ((pair, payload) in expected) {
            val (bucket, key) = pair
            val cache = reopened.allDiskCaches().first { it.first == bucket }.second
            assertTrue("Expected key $key to be present in $bucket", cache.contains(key))
            assertArrayEquals("Payload mismatch for $key in $bucket", payload, cache.get(key))
        }
    }

    @Test
    fun assetCacheManagerAppliesInitialBucketEnabledBeforeConstruction() {
        val root = File(tempRoot, "initial-enabled")
        val allEnabled = AssetCacheManager(
            initialRootDir = root,
            initialTotalLimitBytes = 100L * 1024L * 1024L,
        )
        val defaultTexturesLimit = allEnabled.bucketLimitBytes(CacheBucket.TEXTURES)

        val subsetEnabled = AssetCacheManager(
            initialRootDir = root,
            initialTotalLimitBytes = 100L * 1024L * 1024L,
            initialBucketEnabled = mapOf(
                CacheBucket.SOUNDS to false,
                CacheBucket.STREAMING to false,
            ),
        )
        assertFalse(subsetEnabled.isBucketEnabled(CacheBucket.SOUNDS))
        assertFalse(subsetEnabled.sounds.enabled)
        assertEquals(0L, subsetEnabled.sounds.maxBytes())
        assertEquals(0L, subsetEnabled.bucketLimitBytes(CacheBucket.STREAMING))
        assertTrue(subsetEnabled.textures.maxBytes() > defaultTexturesLimit)
    }

    @Test
    fun deferredIndexingSkipsConstructorScanAndMergesStartupWrites() = runBlocking {
        val root = File(tempRoot, "deferred-startup")
        val texturesDir = File(
            File(File(root, AssetCacheManager.GRIDS_DIR_NAME), GridCacheKey.DEFAULT),
            CacheBucket.TEXTURES.dirName,
        ).apply { mkdirs() }
        val fileCount = 1_000
        val fileSize = 512
        for (i in 0 until fileCount) {
            val file = File(texturesDir, DiskByteCache.hashedFileName("tex_$i"))
            file.writeBytes(ByteArray(fileSize) { ((i + it) and 0xFF).toByte() })
        }

        // Construct with eagerScan = false: zero directory scans or deletions on calling thread.
        val manager = AssetCacheManager(
            initialRootDir = root,
            initialTotalLimitBytes = 64L * 1024L * 1024L,
            freeSpaceProvider = { 2L * 1024L * 1024L * 1024L },
            eagerScan = false,
        )
        assertFalse("Textures bucket should not be indexed synchronously", manager.textures.isIndexed())
        assertEquals(0, manager.textures.entryCount())
        assertEquals(0L, manager.textures.bytesUsed())
        assertEquals(
            fileCount,
            texturesDir.listFiles()?.count { it.isFile && it.name.endsWith(".dat") } ?: 0,
        )

        // Direct lookups before indexing still serve hits without returning false misses.
        assertTrue(manager.textures.contains("tex_0"))
        val directHit = manager.textures.get("tex_0")
        assertNotNull(directHit)
        assertEquals(fileSize, directHit!!.size)
        assertEquals(0.toByte(), directHit[0])

        // Write a new entry during startup before background indexing runs.
        val startupPayload = ByteArray(1024) { 42 }
        manager.textures.putImmediate("startup_new", startupPayload)

        val overviewUpdated = CompletableDeferred<Long>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = BackgroundAssetCacheEngine(
            cacheManager = manager,
            scope = scope,
            sweepIntervalMs = 60_000L,
            onOverviewChanged = { overview ->
                val texStat = overview.buckets.first { it.bucket == CacheBucket.TEXTURES }
                if (texStat.entryCount >= fileCount + 1) {
                    overviewUpdated.complete(texStat.bytesUsed)
                }
            },
        )
        try {
            engine.start()
            withTimeout(10_000) {
                engine.awaitIndexed()
                val reportedBytes = overviewUpdated.await()
                assertEquals(fileCount.toLong() * fileSize + startupPayload.size, reportedBytes)
            }
            assertTrue(manager.textures.isIndexed())
            assertEquals(fileCount + 1, manager.textures.entryCount())
            assertEquals(fileCount.toLong() * fileSize + startupPayload.size, manager.textures.bytesUsed())
            assertArrayEquals(startupPayload, manager.textures.get("startup_new"))
            val lastExisting = manager.textures.get("tex_${fileCount - 1}")
            assertNotNull(lastExisting)
            assertEquals(((fileCount - 1) and 0xFF).toByte(), lastExisting!![0])
        } finally {
            engine.stop()
            scope.cancel()
        }
    }

    @Test
    fun backgroundEnginePrefetchesExtendedBomBakedSlotsAfterTextureEntryRoundTrip() = runBlocking {
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "bg-bom-slots"),
            initialTotalLimitBytes = 16L * 1024L * 1024L,
            freeSpaceProvider = { 2L * 1024L * 1024L * 1024L },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = BackgroundAssetCacheEngine(
            cacheManager = manager,
            scope = scope,
            sweepIntervalMs = 60_000L,
        )
        try {
            val store = SceneStore()
            val selfId = UUID.randomUUID()
            val extendedBySlot = mapOf(
                AvatarTextureSlots.SKIRT_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.HAIR_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.LEFTARM_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.LEFTLEG_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.AUX1_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.AUX2_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.AUX3_BAKED to UUID.randomUUID(),
            )
            val te = TextureEntry.parse(
                TextureEntry(
                    default = FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    faces = extendedBySlot.mapValues { (_, id) ->
                        FaceAppearance(id, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)
                    },
                ).serialize(),
            )!!

            store.putForTest(
                SimObject(
                    localId = 7L,
                    fullId = selfId,
                    pcode = PCode.AVATAR,
                    position = Vec3(10f, 10f, 20f),
                    textures = te,
                ),
            )

            val requestedTextures = mutableSetOf<UUID>()
            engine.prefetchAvatarAssets(
                scene = store,
                selfId = selfId,
                hooks = AvatarPrefetchHooks(
                    requestMesh = {},
                    requestMaterial = {},
                    peekMaterial = { null },
                    requestTexture = { requestedTextures += it },
                    requestSculpt = {},
                ),
            )

            for ((slot, texId) in extendedBySlot) {
                assertTrue("Expected extended baked slot $slot to be prefetched", texId in requestedTextures)
            }
        } finally {
            engine.stop()
            scope.cancel()
        }
    }

    @Test
    fun diskByteCacheSupportsConcurrentReadsWritesAndContains() {
        val dir = File(tempRoot, "concurrent-io")
        val cache = DiskByteCache(dir, initialMaxBytes = 32L * 1024L * 1024L)
        val payloadSize = 8 * 1024
        val sharedKeyCount = 24
        for (i in 0 until sharedKeyCount) {
            cache.putImmediate("shared_$i", ByteArray(payloadSize) { (i + 1).toByte() })
        }

        val threadCount = 8
        val pool = Executors.newFixedThreadPool(threadCount)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(threadCount)
        val failure = AtomicReference<Throwable?>(null)
        val readHits = AtomicInteger(0)
        val writesCompleted = AtomicInteger(0)

        try {
            for (t in 0 until threadCount) {
                pool.submit {
                    try {
                        startGate.await(5, TimeUnit.SECONDS)
                        if (t % 2 == 0) {
                            // Reader threads: verify no corrupt/partial reads across concurrent overwrites.
                            repeat(120) { iter ->
                                val key = "shared_${iter % sharedKeyCount}"
                                assertTrue(cache.contains(key))
                                val bytes = cache.get(key)
                                assertNotNull("Expected non-null read for $key", bytes)
                                assertEquals(payloadSize, bytes!!.size)
                                val firstByte = bytes[0]
                                for (b in bytes) {
                                    if (b != firstByte) {
                                        throw AssertionError("Corrupt/torn read for $key")
                                    }
                                }
                                readHits.incrementAndGet()
                            }
                        } else {
                            // Writer threads: overwrite shared keys and add per-thread keys concurrently.
                            repeat(40) { iter ->
                                val sharedIdx = (t + iter) % sharedKeyCount
                                val fill = ((t * 17 + iter) and 0x7F).toByte()
                                cache.putImmediate("shared_$sharedIdx", ByteArray(payloadSize) { fill })
                                val uniqueKey = "writer_${t}_$iter"
                                cache.putImmediate(uniqueKey, ByteArray(2048) { fill })
                                writesCompleted.incrementAndGet()
                            }
                        }
                    } catch (e: Throwable) {
                        failure.compareAndSet(null, e)
                    } finally {
                        doneGate.countDown()
                    }
                }
            }
            startGate.countDown()
            assertTrue("Concurrent cache operations timed out", doneGate.await(30, TimeUnit.SECONDS))
            failure.get()?.let { throw it }
            assertEquals(4 * 120, readHits.get())
            assertEquals(4 * 40, writesCompleted.get())

            // Verify all unique writes survived without loss.
            for (t in 1 until threadCount step 2) {
                for (iter in 0 until 40) {
                    val uniqueKey = "writer_${t}_$iter"
                    val expectedFill = ((t * 17 + iter) and 0x7F).toByte()
                    assertTrue(cache.contains(uniqueKey))
                    val data = cache.get(uniqueKey)
                    assertNotNull(data)
                    assertEquals(2048, data!!.size)
                    assertEquals(expectedFill, data[0])
                }
            }
            // No leftover temp files.
            val leftoverTmp = dir.listFiles()?.count { it.name.endsWith(".tmp") } ?: 0
            assertEquals(0, leftoverTmp)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun containsChecksInMemoryIndexAndPendingReaderWithoutDiskStat() {
        val dir = File(tempRoot, "contains-mem")
        val cache = DiskByteCache(dir, initialMaxBytes = 1024L * 1024L)
        cache.putImmediate("k1", ByteArray(64) { 9 })
        assertTrue(cache.contains("k1"))
        assertFalse(cache.contains("missing"))

        // Externally delete backing file: contains() must rely on in-memory index without hitting disk.
        val backingFile = File(dir, DiskByteCache.hashedFileName("k1"))
        assertTrue(backingFile.delete())
        assertTrue("Indexed contains() should not perform a synchronous disk stat", cache.contains("k1"))

        // get() gracefully detects missing file and cleans up metadata.
        assertNull(cache.get("k1"))
        assertFalse(cache.contains("k1"))
        assertEquals(0, cache.entryCount())
        assertEquals(0L, cache.bytesUsed())

        // Pending write-behind entries are reported by contains() before hitting disk.
        cache.pendingReader = { key -> if (key == "pending_key") ByteArray(16) { 3 } else null }
        assertTrue(cache.contains("pending_key"))
        assertFalse(cache.contains("other_key"))
    }

    @Test
    fun backgroundEngineSignalsSweepOnPutImmediateFallbackWithoutDoubleCountingAsyncWrites() = runBlocking {
        // Use a single-grid manager with a 64 MiB limit so large writes (> 12 MiB MAX_PENDING_WRITE_BYTES)
        // fit in the TEXTURES bucket (~19.2 MiB) and force synchronous putImmediate() fallback.
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "bg-fallback-sweep"),
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
        )
        val sweepCount = AtomicInteger(0)
        val startupSweepDone = CompletableDeferred<Unit>()
        val fallbackSweepDone = CompletableDeferred<Unit>()
        val asyncSweepDone = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = BackgroundAssetCacheEngine(
            cacheManager = manager,
            scope = scope,
            sweepIntervalMs = 600_000L, // Long interval so only threshold-triggered sweeps fire
            writePurgeThresholdBytes = BackgroundAssetCacheEngine.DEFAULT_WRITE_PURGE_THRESHOLD_BYTES, // 8 MiB
            onOverviewChanged = {
                val n = sweepCount.incrementAndGet()
                if (n == 1) startupSweepDone.complete(Unit)
                if (n == 2) fallbackSweepDone.complete(Unit)
                if (n == 3) asyncSweepDone.complete(Unit)
            },
        )
        try {
            engine.start()
            withTimeout(10_000) {
                engine.awaitIndexed()
                startupSweepDone.await()
            }
            assertEquals(1, sweepCount.get())

            // 1. Force synchronous putImmediate() fallback by writing a 13 MiB payload (> 12 MiB MAX_PENDING_WRITE_BYTES).
            //    This exceeds the 8 MiB threshold and must immediately signal a sweep via onBytesWritten.
            val fallbackPayload = ByteArray(13 * 1024 * 1024) { 0x5A }
            manager.textures.put("fallback_burst", fallbackPayload)
            withTimeout(10_000) {
                fallbackSweepDone.await()
            }
            assertEquals(2, sweepCount.get())

            // 2. Verify async writes are NOT double-counted: write 5 MiB (< 8 MiB threshold, > 4 MiB half-threshold).
            //    If async writes were double-counted (once in writerJob and once in onBytesWritten), 2 * 5 MiB = 10 MiB >= 8 MiB
            //    would falsely trigger a 3rd sweep immediately.
            val asyncHalf = ByteArray(5 * 1024 * 1024) { 0x33 }
            manager.textures.put("async_part_1", asyncHalf)
            engine.flushPendingWrites()
            assertEquals("5 MiB async write must not double-count and trigger an 8 MiB sweep", 2, sweepCount.get())

            // 3. Writing another 4 MiB crosses 8 MiB total (5 + 4 = 9 MiB) and triggers the 3rd sweep.
            val asyncSecond = ByteArray(4 * 1024 * 1024) { 0x44 }
            manager.textures.put("async_part_2", asyncSecond)
            engine.flushPendingWrites()
            withTimeout(10_000) {
                asyncSweepDone.await()
            }
            assertEquals(3, sweepCount.get())
        } finally {
            engine.stop()
            scope.cancel()
        }
        // Detaching hooks clears onBytesWritten.
        for ((_, cache) in manager.allDiskCaches()) {
            assertNull(cache.onBytesWritten)
        }
    }

    @Test
    fun `BackgroundAssetCacheEngine enforces configurable maxPendingWriteBytes while preserving 12 MiB default`() = runBlocking {
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "bg-pending-limit"),
            initialTotalLimitBytes = 32L * AssetCacheManager.BYTES_PER_MIB,
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val defaultEngine = BackgroundAssetCacheEngine(cacheManager = manager, scope = scope)
        assertEquals(BackgroundAssetCacheEngine.MAX_PENDING_WRITE_BYTES, defaultEngine.maxPendingWriteBytes)

        val customCap = 64L * 1024L
        val boundedEngine = BackgroundAssetCacheEngine(
            cacheManager = manager,
            scope = scope,
            sweepIntervalMs = 600_000L,
            maxPendingWriteBytes = customCap,
        )
        assertEquals(customCap, boundedEngine.maxPendingWriteBytes)
        try {
            boundedEngine.start()
            withTimeout(10_000) {
                boundedEngine.awaitIndexed()
            }

            // Payload larger than customCap (64 KiB) must bypass async queue and fall back to synchronous disk write.
            val oversized = ByteArray(96 * 1024) { 0x2A }
            manager.textures.put("oversized_payload", oversized)
            boundedEngine.flushPendingWrites()
            assertEquals(0L, boundedEngine.telemetry.value.completedWrites)
            assertArrayEquals(oversized, manager.textures.get("oversized_payload"))

            // Payload within customCap must enqueue and complete via background writer.
            val small = ByteArray(16 * 1024) { 0x4B }
            manager.textures.put("small_payload", small)
            boundedEngine.flushPendingWrites()
            assertEquals(1L, boundedEngine.telemetry.value.completedWrites)
            assertArrayEquals(small, manager.textures.get("small_payload"))
        } finally {
            boundedEngine.stop()
            scope.cancel()
        }
    }

    @Test
    fun assetCacheManagerInvokesOnStreamingDirDeletedBeforeRemovingStreamingDirectories() {
        val deletedCalls = mutableListOf<Pair<File, Boolean>>()
        val initialRoot = File(tempRoot, "streaming-cb-initial")
        val manager = AssetCacheManager(
            initialRootDir = initialRoot,
            initialTotalLimitBytes = 512L * 1024L,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 24L * 1024L,
                autoPurgeEnabled = true,
            ),
            freeSpaceProvider = { 4L * 1024L }, // Low disk for inactive auto-purge check below
            initialGridKey = Grid.AGNI.key,
            onStreamingDirDeleted = { dir ->
                val uidExists = File(dir, "0001.uid").exists()
                deletedCalls += dir.canonicalFile to uidExists
            },
        )

        fun seedStreamingDir(dir: File, payloadBytes: Int = 1024): File {
            dir.mkdirs()
            File(dir, "0001.uid").writeBytes(ByteArray(16) { 0x01 })
            File(dir, "segment.exo").writeBytes(ByteArray(payloadBytes) { 0x02 })
            return dir
        }

        // 1. clearGrid on inactive grid invokes callback before removing streaming dir.
        val osgridStreaming = seedStreamingDir(File(manager.gridDirectory(Grid.OSGRID.key), CacheBucket.STREAMING.dirName))
        manager.clearGrid(Grid.OSGRID.key)
        assertEquals(1, deletedCalls.size)
        assertEquals(osgridStreaming.canonicalFile, deletedCalls[0].first)
        assertTrue("onStreamingDirDeleted must run before clearGrid removes files", deletedCalls[0].second)
        assertFalse(osgridStreaming.exists())

        // 2. clearAllGrids invokes callback for inactive grids and legacy un-namespaced streaming dir before deletion.
        deletedCalls.clear()
        val aditiStreaming = seedStreamingDir(File(manager.gridDirectory(Grid.ADITI.key), CacheBucket.STREAMING.dirName))
        val legacyStreaming = seedStreamingDir(File(initialRoot, CacheBucket.STREAMING.dirName))
        manager.clearAllGrids()
        assertEquals(
            setOf(aditiStreaming.canonicalFile to true, legacyStreaming.canonicalFile to true),
            deletedCalls.toSet(),
        )
        assertFalse(aditiStreaming.exists())
        assertFalse(legacyStreaming.exists())

        // 3. cleanupLegacyUnnamespacedCaches invokes callback before deletion.
        deletedCalls.clear()
        val legacyStreaming2 = seedStreamingDir(File(initialRoot, CacheBucket.STREAMING.dirName))
        manager.cleanupLegacyUnnamespacedCaches()
        assertEquals(listOf(legacyStreaming2.canonicalFile to true), deletedCalls)
        assertFalse(legacyStreaming2.exists())

        // 4. deleteInactiveUnit during auto-purge invokes callback before deleting inactive streaming dir.
        deletedCalls.clear()
        val purgeStreaming = seedStreamingDir(
            File(manager.gridDirectory(Grid.OSGRID.key), CacheBucket.STREAMING.dirName),
            payloadBytes = 32 * 1024,
        )
        val purgeSummary = manager.autoPurgeIfNeeded(nowMs = 1_000_000L)
        assertTrue("Auto-purge must reclaim inactive streaming dir", purgeSummary.bytesFreed >= 32L * 1024L)
        assertEquals(listOf(purgeStreaming.canonicalFile to true), deletedCalls)
        assertFalse(purgeStreaming.exists())

        // 5. configureLocation with clearOldLocation=true invokes callback for all streaming dirs under old root.
        deletedCalls.clear()
        val oldAgniStreaming = seedStreamingDir(File(manager.gridDirectory(Grid.AGNI.key), CacheBucket.STREAMING.dirName))
        val oldAditiStreaming = seedStreamingDir(File(manager.gridDirectory(Grid.ADITI.key), CacheBucket.STREAMING.dirName))
        val oldLegacyStreaming = seedStreamingDir(File(initialRoot, CacheBucket.STREAMING.dirName))
        val relocatedRoot = File(tempRoot, "streaming-cb-relocated")
        val relocateResult = manager.configureLocation(relocatedRoot, isExternal = true, clearOldLocation = true)
        assertTrue(relocateResult.changed)
        assertTrue(relocateResult.cleanupWarnings.isEmpty())
        assertEquals(
            setOf(
                oldAgniStreaming.canonicalFile to true,
                oldAditiStreaming.canonicalFile to true,
                oldLegacyStreaming.canonicalFile to true,
            ),
            deletedCalls.toSet(),
        )
        assertFalse(initialRoot.exists())
    }

    @Test
    fun formatBytesAndFormatMbBudgetRespectLocaleAcrossGermanFrenchAndArabic() {
        val arLocale = Locale.forLanguageTag("ar")
        val arEgLocale = Locale.forLanguageTag("ar-EG")
        val oneAndHalfGiB = AssetCacheManager.BYTES_PER_GIB + (AssetCacheManager.BYTES_PER_GIB / 2L)
        val oneAndHalfMiB = AssetCacheManager.BYTES_PER_MIB + (AssetCacheManager.BYTES_PER_MIB / 2L)

        assertEquals("1.50 GB", AssetCacheManager.formatBytes(oneAndHalfGiB, Locale.US))
        assertEquals("1,50 GB", AssetCacheManager.formatBytes(oneAndHalfGiB, Locale.GERMANY))
        assertEquals("1,50 GB", AssetCacheManager.formatBytes(oneAndHalfGiB, Locale.FRANCE))
        assertEquals("1,5 MB", AssetCacheManager.formatBytes(oneAndHalfMiB, Locale.GERMANY))
        assertEquals("1,5 MB", AssetCacheManager.formatBytes(oneAndHalfMiB, Locale.FRANCE))
        assertEquals("2 KB", AssetCacheManager.formatBytes(2048L, Locale.GERMANY))
        assertEquals("512 B", AssetCacheManager.formatBytes(512L, Locale.GERMANY))
        assertEquals(String.format(arLocale, "%.2f GB", 1.5), AssetCacheManager.formatBytes(oneAndHalfGiB, arLocale))
        assertEquals(String.format(arEgLocale, "%.1f MB", 1.5), AssetCacheManager.formatBytes(oneAndHalfMiB, arEgLocale))

        assertEquals("1.5 GB", AssetCacheManager.formatMbBudget(1536, Locale.US))
        assertEquals("1,5 GB", AssetCacheManager.formatMbBudget(1536, Locale.GERMANY))
        assertEquals("1,5 GB", AssetCacheManager.formatMbBudget(1536, Locale.FRANCE))
        assertEquals("2 GB", AssetCacheManager.formatMbBudget(2048, Locale.GERMANY))
        assertEquals("512 MB", AssetCacheManager.formatMbBudget(512, Locale.FRANCE))
        assertEquals(String.format(arLocale, "%.1f GB", 1.5), AssetCacheManager.formatMbBudget(1536, arLocale))
        assertEquals(String.format(arEgLocale, "%d GB", 2), AssetCacheManager.formatMbBudget(2048, arEgLocale))

        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            assertEquals("1,50 GB", AssetCacheManager.formatBytes(oneAndHalfGiB))
            assertEquals("1,5 GB", AssetCacheManager.formatMbBudget(1536))
            Locale.setDefault(Locale.FRANCE)
            assertEquals("1,5 MB", AssetCacheManager.formatBytes(oneAndHalfMiB))
            assertEquals("1,5 GB", AssetCacheManager.formatMbBudget(1536))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun prefetchAvatarAssetsResolvesGltfPbrBomSentinelsAndDropsUnresolvedSentinels() {
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "prefetch-bom-pbr"),
            initialTotalLimitBytes = 64L * 1024L * 1024L,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val engine = BackgroundAssetCacheEngine(cacheManager = manager, scope = scope)
        try {
            val avatarId = UUID.randomUUID()
            val matId = UUID.randomUUID()
            val normalMapTex = UUID.randomUUID()
            val bakedUpperTex = UUID.randomUUID()
            val bakedHeadTex = UUID.randomUUID()

            // Material uses BoM sentinels on BASE_COLOR (upper), EMISSIVE (lower -> invisible),
            // OCCLUSION (head), plus a regular non-sentinel NORMAL texture.
            val pbrMaterial = GltfMaterial(
                textures = mapOf(
                    TextureSlot.BASE_COLOR to AvatarTextureSlots.BOM_UPPER,
                    TextureSlot.EMISSIVE to AvatarTextureSlots.BOM_LOWER,
                    TextureSlot.OCCLUSION to AvatarTextureSlots.BOM_HEAD,
                    TextureSlot.NORMAL to normalMapTex,
                ),
            )

            // 1. Before appearance/textures arrive: no BoM sentinels are enqueued, only non-sentinel PBR textures.
            val storeWithoutAppearance = SceneStore()
            storeWithoutAppearance.putForTest(
                SimObject(
                    localId = 1L,
                    fullId = avatarId,
                    pcode = PCode.AVATAR,
                    position = Vec3(10f, 10f, 20f),
                    textures = null,
                ),
            )
            storeWithoutAppearance.putForTest(
                SimObject(
                    localId = 10L,
                    fullId = UUID.randomUUID(),
                    parentId = 1L,
                    attachmentPoint = 1, // CHEST
                    materialIds = listOf(matId),
                ),
            )

            val requestedBeforeAppearance = mutableListOf<UUID>()
            val countBefore = engine.prefetchAvatarAssets(
                scene = storeWithoutAppearance,
                selfId = avatarId,
                hooks = AvatarPrefetchHooks(
                    requestMaterial = {},
                    peekMaterial = { if (it == matId) pbrMaterial else null },
                    requestTexture = { requestedBeforeAppearance += it },
                ),
            )
            assertTrue(countBefore >= 2)
            assertEquals(listOf(normalMapTex), requestedBeforeAppearance)
            assertTrue(
                "No BoM sentinel UUID may be enqueued before appearance arrives",
                requestedBeforeAppearance.none { AvatarTextureSlots.isBomSentinel(it) },
            )

            // 2. Once appearance/avatar textures arrive: BoM PBR sentinels resolve to baked UUIDs,
            // invisible baked slots are skipped, and malformed sentinel baked slots are still rejected by warmTexture.
            val storeWithAppearance = SceneStore()
            val avatarTextures = TextureEntry(
                default = FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                faces = mapOf(
                    AvatarTextureSlots.UPPER_BAKED to FaceAppearance(bakedUpperTex, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    AvatarTextureSlots.LOWER_BAKED to FaceAppearance(AvatarTextureSlots.IMG_INVISIBLE, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    AvatarTextureSlots.HEAD_BAKED to FaceAppearance(bakedHeadTex, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    // Malformed baked slot containing a raw sentinel must still be filtered by warmTexture.
                    AvatarTextureSlots.AUX1_BAKED to FaceAppearance(AvatarTextureSlots.BOM_AUX1, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                ),
            )
            storeWithAppearance.putForTest(
                SimObject(
                    localId = 1L,
                    fullId = avatarId,
                    pcode = PCode.AVATAR,
                    position = Vec3(10f, 10f, 20f),
                    textures = avatarTextures,
                ),
            )
            storeWithAppearance.putForTest(
                SimObject(
                    localId = 10L,
                    fullId = UUID.randomUUID(),
                    parentId = 1L,
                    attachmentPoint = 1, // CHEST
                    materialIds = listOf(matId),
                ),
            )

            val requestedAfterAppearance = mutableListOf<UUID>()
            val countAfter = engine.prefetchAvatarAssets(
                scene = storeWithAppearance,
                selfId = avatarId,
                hooks = AvatarPrefetchHooks(
                    requestMaterial = {},
                    peekMaterial = { if (it == matId) pbrMaterial else null },
                    requestTexture = { requestedAfterAppearance += it },
                ),
            )
            assertTrue(countAfter >= 4)
            assertTrue("Resolved baked upper texture should be warmed", bakedUpperTex in requestedAfterAppearance)
            assertTrue("Resolved baked head texture should be warmed", bakedHeadTex in requestedAfterAppearance)
            assertTrue("Non-sentinel PBR normal texture should be warmed", normalMapTex in requestedAfterAppearance)
            assertFalse("Invisible baked texture must not be warmed", AvatarTextureSlots.IMG_INVISIBLE in requestedAfterAppearance)
            assertTrue(
                "No BoM sentinel UUID may ever reach hooks.requestTexture",
                requestedAfterAppearance.none { AvatarTextureSlots.isBomSentinel(it) },
            )
        } finally {
            engine.stop()
            scope.cancel()
        }
    }

    @Test
    fun prefetchAvatarAssetsWarmsGltfOverrideTexturesResolvesBomAndDeduplicates() {
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "prefetch-gltf-overrides"),
            initialTotalLimitBytes = 64L * 1024L * 1024L,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val engine = BackgroundAssetCacheEngine(cacheManager = manager, scope = scope)
        try {
            val avatarId = UUID.randomUUID()
            val matId = UUID.randomUUID()
            val sharedTex = UUID.randomUUID()
            val overrideNormalTex = UUID.randomUUID()
            val overrideMrTex = UUID.randomUUID()
            val outOfBoundsTex = UUID.randomUUID()
            val bakedUpperTex = UUID.randomUUID()

            val baseMaterial = GltfMaterial(
                textures = mapOf(TextureSlot.BASE_COLOR to sharedTex),
            )
            val overridePayload = OverridePayload(
                localId = 10,
                faces = listOf(
                    0 to MaterialOverride(
                        textures = listOf(
                            AvatarTextureSlots.BOM_UPPER, // BASE_COLOR (0)
                            overrideNormalTex, // NORMAL (1)
                            null, // METALLIC_ROUGHNESS (2)
                            AvatarTextureSlots.BOM_LOWER, // EMISSIVE (3)
                            sharedTex, // OCCLUSION (4) - duplicates base material texture
                            outOfBoundsTex, // index 5 outside TextureSlot.entries - must be skipped
                        ),
                    ),
                    1 to MaterialOverride(
                        textures = listOf(
                            FaceAppearance.BLANK_ID, // filtered by warmTexture
                            AvatarTextureSlots.IMG_INVISIBLE, // filtered
                            overrideMrTex, // METALLIC_ROUGHNESS (2)
                        ),
                    ),
                ),
            )

            // 1. Before appearance arrives: non-sentinel override textures warm once; BoM, blank, invisible,
            // and out-of-range entries are skipped.
            val storeWithoutAppearance = SceneStore()
            storeWithoutAppearance.putForTest(
                SimObject(
                    localId = 1L,
                    fullId = avatarId,
                    pcode = PCode.AVATAR,
                    position = Vec3(10f, 10f, 20f),
                    textures = null,
                ),
            )
            storeWithoutAppearance.putForTest(
                SimObject(
                    localId = 10L,
                    fullId = UUID.randomUUID(),
                    parentId = 1L,
                    attachmentPoint = 1, // CHEST
                    materialIds = listOf(matId),
                ),
            )
            storeWithoutAppearance.applyOverride(overridePayload)

            val requestedBefore = mutableListOf<UUID>()
            val countBefore = engine.prefetchAvatarAssets(
                scene = storeWithoutAppearance,
                selfId = avatarId,
                hooks = AvatarPrefetchHooks(
                    requestMaterial = {},
                    peekMaterial = { if (it == matId) baseMaterial else null },
                    requestTexture = { requestedBefore += it },
                ),
            )
            assertEquals(4, countBefore) // 1 material + 3 distinct textures
            assertEquals(setOf(sharedTex, overrideNormalTex, overrideMrTex), requestedBefore.toSet())
            assertEquals("Duplicate UUIDs across base material and override must be deduplicated", 3, requestedBefore.size)
            assertFalse("Out-of-range override texture entry must be skipped", outOfBoundsTex in requestedBefore)
            assertTrue(
                "No BoM sentinel UUID may be enqueued before appearance arrives",
                requestedBefore.none { AvatarTextureSlots.isBomSentinel(it) },
            )

            // 2. After appearance arrives: BoM sentinels in overrides resolve to baked textures;
            // invisible baked slots remain skipped.
            val storeWithAppearance = SceneStore()
            storeWithAppearance.putForTest(
                SimObject(
                    localId = 1L,
                    fullId = avatarId,
                    pcode = PCode.AVATAR,
                    position = Vec3(10f, 10f, 20f),
                    textures = TextureEntry(
                        default = FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                        faces = mapOf(
                            AvatarTextureSlots.UPPER_BAKED to FaceAppearance(bakedUpperTex, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                            AvatarTextureSlots.LOWER_BAKED to FaceAppearance(AvatarTextureSlots.IMG_INVISIBLE, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                        ),
                    ),
                ),
            )
            storeWithAppearance.putForTest(
                SimObject(
                    localId = 10L,
                    fullId = UUID.randomUUID(),
                    parentId = 1L,
                    attachmentPoint = 1, // CHEST
                    materialIds = listOf(matId),
                ),
            )
            storeWithAppearance.applyOverride(overridePayload)

            val requestedAfter = mutableListOf<UUID>()
            val countAfter = engine.prefetchAvatarAssets(
                scene = storeWithAppearance,
                selfId = avatarId,
                hooks = AvatarPrefetchHooks(
                    requestMaterial = {},
                    peekMaterial = { if (it == matId) baseMaterial else null },
                    requestTexture = { requestedAfter += it },
                ),
            )
            assertEquals(5, countAfter) // 1 material + 4 distinct textures
            assertEquals(setOf(bakedUpperTex, sharedTex, overrideNormalTex, overrideMrTex), requestedAfter.toSet())
            assertEquals("Each distinct texture must be requested once", 4, requestedAfter.size)
            assertFalse("Invisible baked slot must not be warmed", AvatarTextureSlots.IMG_INVISIBLE in requestedAfter)
            assertFalse("Out-of-range override texture entry must be skipped", outOfBoundsTex in requestedAfter)
            assertTrue(
                "No BoM sentinel UUID may reach hooks.requestTexture",
                requestedAfter.none { AvatarTextureSlots.isBomSentinel(it) },
            )
        } finally {
            engine.stop()
            scope.cancel()
        }
    }

    private fun minimalOggVorbisBytes(): ByteArray {
        // Minimal Ogg page wrapping a Vorbis identification header packet (channels=1, rate=44100).
        val vorbisId = ByteArray(30)
        vorbisId[0] = 1
        "vorbis".toByteArray(Charsets.US_ASCII).copyInto(vorbisId, 1)
        vorbisId[11] = 1 // channels = 1
        // 44100 little-endian = 0x0000AC44
        vorbisId[12] = 0x44
        vorbisId[13] = 0xAC.toByte()
        vorbisId[14] = 0x00
        vorbisId[15] = 0x00

        val out = ByteArrayOutputStream()
        out.write("OggS".toByteArray(Charsets.US_ASCII)) // capture_pattern
        out.write(0) // version
        out.write(0x02) // BOS flag
        repeat(8) { out.write(0) } // granule_position
        repeat(4) { out.write(0) } // bitstream_serial_number
        repeat(4) { out.write(0) } // page_sequence_number
        repeat(4) { out.write(0) } // checksum (not checked by OggInfo)
        out.write(1) // page_segments
        out.write(vorbisId.size) // segment_table[0]
        out.write(vorbisId)
        return out.toByteArray()
    }
}
