package app.linkpoint.core

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.AvatarPrefetchHooks
import app.linkpoint.core.cache.BackgroundAssetCacheEngine
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.cache.DiskSpacePolicy
import app.linkpoint.core.cache.PurgeReason
import app.linkpoint.core.cache.PurgeResult
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class DiskPressureWriteGateTest {
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("linkpoint-disk-pressure-test").toFile()
    }

    @After
    fun tearDown() {
        val _ = tempRoot.deleteRecursively()
    }

    @Test
    fun hysteresisActivatesBelowMinFreeStaysActiveInDeadbandAndClearsAboveHeadroom() {
        // minFreeDiskBytes = 600 MiB -> safetyHeadroom = min(600 / 6, 128) = 100 MiB -> clear threshold = 700 MiB.
        val minFree = 600L * AssetCacheManager.BYTES_PER_MIB
        val headroom = 100L * AssetCacheManager.BYTES_PER_MIB
        val simulatedFree = AtomicLong(minFree + 10L * AssetCacheManager.BYTES_PER_MIB)
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "hysteresis"),
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = minFree,
                autoPurgeEnabled = true,
                maxAssetAgeMs = 0L,
            ),
            freeSpaceProvider = { simulatedFree.get() },
        )

        // Above minFree -> pressure inactive.
        assertFalse(manager.overview().diskPressureActive)
        assertFalse(manager.isDiskPressureActive())

        // Drop below minFree -> pressure activates.
        simulatedFree.set(minFree - 1L)
        assertTrue(manager.overview().diskPressureActive)
        assertTrue(manager.isDiskPressureActive())

        // Recover above minFree, but still below minFree + safetyHeadroom -> stays active (hysteresis deadband).
        simulatedFree.set(minFree)
        assertTrue(manager.overview().diskPressureActive)
        assertTrue(manager.isDiskPressureActive())

        simulatedFree.set(minFree + headroom - 1L)
        assertTrue(manager.autoPurgeIfNeeded(nowMs = 1_000L).diskPressureActive)
        assertTrue(manager.isDiskPressureActive())

        // Reach minFree + safetyHeadroom -> pressure clears.
        simulatedFree.set(minFree + headroom)
        assertFalse(manager.autoPurgeIfNeeded(nowMs = 2_000L).diskPressureActive)
        assertFalse(manager.isDiskPressureActive())

        // Verify safetyHeadroom cap at 128 MiB when minFreeDiskBytes = 1200 MiB (1200 / 6 = 200 MiB, capped to 128 MiB).
        val largeMinFree = 1200L * AssetCacheManager.BYTES_PER_MIB
        val cappedHeadroom = 128L * AssetCacheManager.BYTES_PER_MIB
        manager.setDiskSpacePolicy(
            DiskSpacePolicy(
                minFreeDiskBytes = largeMinFree,
                autoPurgeEnabled = true,
                maxAssetAgeMs = 0L,
            ),
        )
        simulatedFree.set(largeMinFree - 1L)
        assertTrue(manager.overview().diskPressureActive)

        simulatedFree.set(largeMinFree + cappedHeadroom - 1L)
        assertTrue(manager.overview().diskPressureActive)

        simulatedFree.set(largeMinFree + cappedHeadroom)
        assertFalse(manager.overview().diskPressureActive)
    }

    @Test
    fun diskByteCachePutAndPutImmediateWriteZeroBytesUnderPressureAndResumeWhenCleared() {
        val freeSpaceCalls = AtomicInteger(0)
        val minFree = 60L * 1024L
        val simulatedFree = AtomicLong(200L * 1024L)
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "write-gate"),
            initialTotalLimitBytes = 512L * 1024L,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = minFree,
                autoPurgeEnabled = false,
                maxAssetAgeMs = 0L,
            ),
            freeSpaceProvider = {
                freeSpaceCalls.incrementAndGet()
                simulatedFree.get()
            },
        )

        // Seed an existing entry while healthy.
        val existingPayload = ByteArray(1024) { 0x1A }
        manager.textures.put("existing", existingPayload)
        assertArrayEquals(existingPayload, manager.textures.get("existing"))
        val bytesBeforePressure = manager.textures.bytesUsed()

        // Activate pressure via overview().
        simulatedFree.set(minFree - 1024L)
        assertTrue(manager.overview().diskPressureActive)
        val callsAfterOverview = freeSpaceCalls.get()

        // Both put() and putImmediate() skip writes and do not invoke freeSpaceProvider.
        manager.textures.put("blocked-put", ByteArray(2048) { 0x2B })
        assertFalse(manager.textures.putImmediate("blocked-imm", ByteArray(2048) { 0x3C }))
        assertEquals(bytesBeforePressure, manager.textures.bytesUsed())
        assertNull(manager.textures.get("blocked-put"))
        assertNull(manager.textures.get("blocked-imm"))
        assertEquals(
            "DiskByteCache writes must read volatile state without querying freeSpaceProvider",
            callsAfterOverview,
            freeSpaceCalls.get(),
        )

        // Already-cached entry remains readable while writes are paused.
        assertTrue(manager.textures.contains("existing"))
        assertArrayEquals(existingPayload, manager.textures.get("existing"))

        // Clear pressure above minFree + safetyHeadroom (60 KiB + 10 KiB = 70 KiB) and verify writes resume.
        simulatedFree.set(70L * 1024L)
        assertFalse(manager.overview().diskPressureActive)

        val resumedPayload = ByteArray(2048) { 0x4D }
        manager.textures.put("resumed-put", resumedPayload)
        assertTrue(manager.textures.putImmediate("resumed-imm", resumedPayload))
        assertArrayEquals(resumedPayload, manager.textures.get("resumed-put"))
        assertArrayEquals(resumedPayload, manager.textures.get("resumed-imm"))
    }

    @Test
    fun backgroundEngineEnqueueWriteDropsWithoutSyncFallbackAndResumesAfterPressureClears() = runBlocking {
        val minFree = 60L * 1024L
        val simulatedFree = AtomicLong(200L * 1024L)
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "bg-write-gate"),
            initialTotalLimitBytes = 512L * 1024L,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = minFree,
                autoPurgeEnabled = false,
                maxAssetAgeMs = 0L,
            ),
            freeSpaceProvider = { simulatedFree.get() },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = BackgroundAssetCacheEngine(
            cacheManager = manager,
            scope = scope,
            sweepIntervalMs = 60_000L,
        )
        try {
            engine.start()
            engine.awaitIndexed()

            // Trigger pressure.
            simulatedFree.set(minFree - 1024L)
            assertTrue(manager.overview().diskPressureActive)

            // Even if a standalone DiskByteCache's predicate is not set, enqueueWrite() drops the
            // write and returns true so put() does not fall back to synchronous putImmediate().
            val blocked = ByteArray(4096) { 0x55 }
            manager.gltfAssets.put("blocked-gltf", blocked)
            engine.flushPendingWrites()
            assertEquals(0, manager.gltfAssets.entryCount())
            assertEquals(0L, manager.gltfAssets.bytesUsed())
            assertEquals(0L, engine.telemetry.value.completedWrites)
            assertNull(manager.gltfAssets.get("blocked-gltf"))

            // Also verify direct DiskByteCache.isDiskPressureActive bypass does not bypass enqueueWrite.
            val pressureBypassed = AtomicBoolean(false)
            manager.gltfAssets.isDiskPressureActive = { pressureBypassed.get() }
            manager.gltfAssets.put("blocked-via-enqueue", blocked)
            engine.flushPendingWrites()
            assertEquals(0, manager.gltfAssets.entryCount())
            assertEquals(0L, engine.telemetry.value.completedWrites)

            // Restore normal predicate and clear pressure above upper threshold.
            manager.gltfAssets.isDiskPressureActive = manager::isDiskPressureActive
            simulatedFree.set(70L * 1024L)
            assertFalse(manager.overview().diskPressureActive)

            val resumed = ByteArray(4096) { 0x66 }
            manager.gltfAssets.put("resumed-gltf", resumed)
            engine.flushPendingWrites()
            assertEquals(1, manager.gltfAssets.entryCount())
            assertArrayEquals(resumed, manager.gltfAssets.get("resumed-gltf"))
            assertTrue(engine.telemetry.value.completedWrites >= 1L)
        } finally {
            engine.stop()
            scope.cancel()
        }
    }

    @Test
    fun backgroundEngineAvatarPrefetcherPausesDuringPressureAndResumesWhenCleared() = runBlocking {
        val minFree = 60L * 1024L
        val simulatedFree = AtomicLong(minFree - 1024L)
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "prefetch-gate"),
            initialTotalLimitBytes = 512L * 1024L,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = minFree,
                autoPurgeEnabled = false,
                maxAssetAgeMs = 0L,
            ),
            freeSpaceProvider = { simulatedFree.get() },
        )
        assertTrue(manager.overview().diskPressureActive)

        val store = SceneStore()
        val selfId = UUID.randomUUID()
        val meshId = UUID.randomUUID()
        store.putForTest(
            SimObject(
                localId = 1L,
                fullId = selfId,
                pcode = PCode.AVATAR,
                position = Vec3(10f, 10f, 20f),
            ),
        )
        store.putForTest(
            SimObject(
                localId = 10L,
                fullId = UUID.randomUUID(),
                parentId = 1L,
                attachmentPoint = 1,
                sculpt = SculptInfo(meshId, 5),
            ),
        )

        val meshLatch = CountDownLatch(1)
        val requestedMeshes = AtomicInteger(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = BackgroundAssetCacheEngine(
            cacheManager = manager,
            scope = scope,
            sweepIntervalMs = 60_000L,
        )
        try {
            engine.startAvatarPrefetcher(
                sceneProvider = { store },
                selfIdProvider = { selfId },
                hooks = AvatarPrefetchHooks(
                    requestMesh = {
                        requestedMeshes.incrementAndGet()
                        meshLatch.countDown()
                    },
                ),
                pollIntervalMs = 15L,
            )

            // Direct pass returns 0 while pressure is active.
            assertEquals(
                0,
                engine.prefetchAvatarAssets(
                    scene = store,
                    selfId = selfId,
                    hooks = AvatarPrefetchHooks(requestMesh = { requestedMeshes.incrementAndGet() }),
                ),
            )
            assertFalse("Prefetcher must remain paused while disk pressure is active", meshLatch.await(80, TimeUnit.MILLISECONDS))
            assertEquals(0, requestedMeshes.get())

            // Clear pressure -> prefetcher runs catch-up pass without needing another scene change.
            simulatedFree.set(70L * 1024L)
            assertFalse(manager.overview().diskPressureActive)
            assertTrue("Prefetcher should resume after disk pressure clears", meshLatch.await(3, TimeUnit.SECONDS))
            assertTrue(requestedMeshes.get() >= 1)
        } finally {
            engine.stop()
            scope.cancel()
        }
    }

    @Test
    fun recordExternalBytesWrittenTriggersBackgroundSweepAtThreshold() = runBlocking {
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "ext-write-sweep"),
            initialTotalLimitBytes = 512L * 1024L,
            freeSpaceProvider = { 2L * AssetCacheManager.BYTES_PER_GIB },
        )
        val initialSweepLatch = CountDownLatch(1)
        val thresholdSweepLatch = CountDownLatch(1)
        val sweepCount = AtomicInteger(0)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val engine = BackgroundAssetCacheEngine(
            cacheManager = manager,
            scope = scope,
            sweepIntervalMs = 60_000L,
            writePurgeThresholdBytes = 8L * 1024L,
            onOverviewChanged = {
                val n = sweepCount.incrementAndGet()
                if (n == 1) initialSweepLatch.countDown()
                if (n >= 2) thresholdSweepLatch.countDown()
            },
        )
        try {
            engine.start()
            assertTrue("Initial startup sweep should complete", initialSweepLatch.await(3, TimeUnit.SECONDS))

            // Below threshold -> no sweep yet.
            engine.recordExternalBytesWritten(4L * 1024L)
            assertFalse(thresholdSweepLatch.await(60, TimeUnit.MILLISECONDS))

            // Crossing threshold triggers sweep immediately instead of waiting for sweepIntervalMs.
            engine.recordExternalBytesWritten(4L * 1024L)
            assertTrue("Crossing writePurgeThresholdBytes should trigger sweep", thresholdSweepLatch.await(3, TimeUnit.SECONDS))
        } finally {
            engine.stop()
            scope.cancel()
        }
    }

    @Test
    fun autoPurgeReclaimsSoundsExternalReclaimerInTier2BeforeTier3EvictsTexturesOrGltf() {
        val simulatedFree = AtomicLong(10L * 1024L)
        val stagedSoundBytes = AtomicLong(24L * 1024L)
        val reclaimedBuckets = mutableListOf<CacheBucket>()
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "tier2-sounds"),
            initialTotalLimitBytes = 512L * 1024L,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 24L * 1024L,
                highWaterRatio = 0.90f,
                lowWaterRatio = 0.75f,
                maxAssetAgeMs = 0L,
                autoPurgeEnabled = true,
            ),
            externalBytesProvider = { bucket ->
                if (bucket == CacheBucket.SOUNDS) stagedSoundBytes.get() else 0L
            },
            externalReclaimer = { bucket, bytesToFree ->
                reclaimedBuckets.add(bucket)
                if (bucket == CacheBucket.SOUNDS && stagedSoundBytes.get() > 0L) {
                    val freed = minOf(stagedSoundBytes.get(), bytesToFree)
                    stagedSoundBytes.addAndGet(-freed)
                    PurgeResult(filesRemoved = 3, bytesFreed = freed)
                } else {
                    PurgeResult()
                }
            },
            freeSpaceProvider = { simulatedFree.get() },
        )

        val now = 2_000_000L
        val texPayload = ByteArray(16 * 1024) { 0x11 }
        val gltfPayload = ByteArray(16 * 1024) { 0x22 }
        assertTrue(manager.textures.putImmediate("scene_tex", texPayload, timestampMs = now - 10_000L))
        assertTrue(manager.gltfAssets.putImmediate("avatar_gltf", gltfPayload, timestampMs = now - 5_000L))

        val summary = manager.autoPurgeIfNeeded(nowMs = now)
        assertEquals(PurgeReason.LOW_DISK_SPACE, summary.reason)
        assertTrue("CacheBucket.SOUNDS should be reclaimed in Tier 2", CacheBucket.SOUNDS in reclaimedBuckets)
        assertTrue("Tier 2 sound reclamation should satisfy deficit", summary.bytesFreed >= 18L * 1024L)
        assertArrayEquals("Scene texture should survive when Tier 2 sounds satisfy deficit", texPayload, manager.textures.get("scene_tex"))
        assertArrayEquals("glTF asset should survive when Tier 2 sounds satisfy deficit", gltfPayload, manager.gltfAssets.get("avatar_gltf"))
    }
}
