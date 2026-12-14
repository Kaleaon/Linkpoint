package app.linkpoint.core

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.DiskSpacePolicy
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class CacheOverviewOffLockTest {

    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("linkpoint-cache-offlock-test").toFile()
    }

    @After
    fun tearDown() {
        val _ = tempRoot.deleteRecursively()
    }

    @Test
    fun initialOverviewPerformsZeroIoAndSkipsProviders() {
        val baseDir = File(tempRoot, "initial-overview")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val aditiKey = GridCacheKey.fromGrid(Grid.ADITI)

        // Seed files across active and inactive grids before cold-launch construction.
        val seeder = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            initialGridKey = agniKey,
        )
        seeder.textures.putImmediate("active-tex", ByteArray(2048) { 1 })
        assertTrue(seeder.switchGrid(aditiKey))
        seeder.textures.putImmediate("inactive-tex", ByteArray(4096) { 2 })

        val externalBytesCalls = AtomicInteger(0)
        val externalCountCalls = AtomicInteger(0)
        val freeSpaceCalls = AtomicInteger(0)
        val inactiveWalkCalls = AtomicInteger(0)

        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 512L * AssetCacheManager.BYTES_PER_MIB,
                autoPurgeEnabled = true,
            ),
            externalBytesProvider = {
                externalBytesCalls.incrementAndGet()
                1024L
            },
            externalEntryCountProvider = {
                externalCountCalls.incrementAndGet()
                1
            },
            freeSpaceProvider = {
                freeSpaceCalls.incrementAndGet()
                10L * AssetCacheManager.BYTES_PER_GIB
            },
            initialGridKey = agniKey,
            eagerScan = false,
        )
        val defaultScanner = manager.inactiveGridDirectorySizeProvider
        manager.inactiveGridDirectorySizeProvider = { dir ->
            inactiveWalkCalls.incrementAndGet()
            defaultScanner(dir)
        }

        val initial = manager.initialOverview()

        assertEquals(0, externalBytesCalls.get())
        assertEquals(0, externalCountCalls.get())
        assertEquals(0, freeSpaceCalls.get())
        assertEquals(0, inactiveWalkCalls.get())
        assertEquals(agniKey, initial.activeGridKey)
        assertEquals(64L * AssetCacheManager.BYTES_PER_MIB, initial.totalLimitBytes)
        assertEquals(0L, initial.freeDiskBytes)
        assertFalse(initial.diskPressureActive)
        assertEquals(CacheBucket.entries.size, initial.buckets.size)
        assertEquals(0L, initial.totalBytesUsed)
        assertEquals(0L, initial.allGridsBytesUsed)
        assertEquals(1, initial.cachedGridCount)
    }

    @Test
    fun inactiveGridSummaryIsCachedPerGenerationAndRescannedOnTopologyChanges() {
        val baseDir = File(tempRoot, "inactive-summary-cache")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val aditiKey = GridCacheKey.fromGrid(Grid.ADITI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)

        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
        )
        manager.textures.putImmediate("agni-k", ByteArray(1024) { 1 })
        assertTrue(manager.switchGrid(aditiKey))
        manager.textures.putImmediate("aditi-k", ByteArray(2048) { 2 })
        assertTrue(manager.switchGrid(osgridKey))
        manager.textures.putImmediate("osgrid-k", ByteArray(4096) { 3 })
        assertTrue(manager.switchGrid(agniKey))

        val walkCount = AtomicInteger(0)
        val defaultScanner = manager.inactiveGridDirectorySizeProvider
        manager.inactiveGridDirectorySizeProvider = { dir ->
            walkCount.incrementAndGet()
            defaultScanner(dir)
        }

        // First overview scans the 2 inactive grids once; subsequent calls hit the cache.
        repeat(5) {
            val ov = manager.overview()
            assertEquals(agniKey, ov.activeGridKey)
            assertEquals(1024L, ov.totalBytesUsed)
            assertEquals(1024L + 2048L + 4096L, ov.allGridsBytesUsed)
            assertEquals(3, ov.cachedGridCount)
        }
        assertEquals("Two inactive grids should be scanned exactly once", 2, walkCount.get())

        // switchGrid() increments generation and invalidates the cached summary.
        assertTrue(manager.switchGrid(aditiKey))
        repeat(3) {
            val ov = manager.overview()
            assertEquals(aditiKey, ov.activeGridKey)
            assertEquals(2048L, ov.totalBytesUsed)
            assertEquals(1024L + 2048L + 4096L, ov.allGridsBytesUsed)
            assertEquals(3, ov.cachedGridCount)
        }
        assertEquals("switchGrid() should trigger a single rescan of the 2 inactive grids", 4, walkCount.get())

        // clearGrid() on an inactive grid invalidates the cached summary and updates counts.
        manager.clearGrid(osgridKey)
        repeat(3) {
            val ov = manager.overview()
            assertEquals(2048L, ov.totalBytesUsed)
            assertEquals(2048L + 1024L, ov.allGridsBytesUsed)
            assertEquals(2, ov.cachedGridCount)
        }
        assertEquals("clearGrid() should trigger a single rescan of remaining 1 inactive grid", 5, walkCount.get())

        // clearAllGrids() invalidates the cached summary and removes remaining inactive grids.
        manager.clearAllGrids()
        repeat(2) {
            val ov = manager.overview()
            assertEquals(0L, ov.totalBytesUsed)
            assertEquals(0L, ov.allGridsBytesUsed)
            assertEquals(1, ov.cachedGridCount)
        }
        assertEquals("No inactive grids remain after clearAllGrids()", 5, walkCount.get())

        // configureLocation() invalidates cached summary for a new root containing an inactive grid.
        val newBaseDir = File(tempRoot, "relocated-root")
        val relocatedInactiveDir = File(File(newBaseDir, AssetCacheManager.GRIDS_DIR_NAME), agniKey).apply { mkdirs() }
        File(relocatedInactiveDir, "preseeded.dat").writeBytes(ByteArray(3072) { 7 })
        manager.configureLocation(newBaseDir, isExternal = true, clearOldLocation = false)
        repeat(2) {
            val ov = manager.overview()
            assertEquals(0L, ov.totalBytesUsed)
            assertEquals(3072L, ov.allGridsBytesUsed)
            assertEquals(1, ov.cachedGridCount)
        }
        assertEquals("configureLocation() should rescan inactive grids in new root once", 6, walkCount.get())
    }

    @Test
    fun overviewAndAutoPurgeDoNotHoldAssetCacheManagerLockDuringSlowProviders() {
        val baseDir = File(tempRoot, "concurrency-offlock")
        val overviewEntered = CountDownLatch(1)
        val overviewRelease = CountDownLatch(1)
        val purgeEntered = CountDownLatch(1)
        val purgeRelease = CountDownLatch(1)
        val blockExternal = AtomicReference(true)
        val blockFreeSpace = AtomicReference(false)

        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 32L * AssetCacheManager.BYTES_PER_MIB,
            externalBytesProvider = { bucket ->
                if (bucket == CacheBucket.STREAMING && blockExternal.get()) {
                    overviewEntered.countDown()
                    val _ = overviewRelease.await(5, TimeUnit.SECONDS)
                }
                512L
            },
            freeSpaceProvider = {
                if (blockFreeSpace.get()) {
                    purgeEntered.countDown()
                    val _ = purgeRelease.await(5, TimeUnit.SECONDS)
                }
                2L * AssetCacheManager.BYTES_PER_GIB
            },
            initialGridKey = GridCacheKey.fromGrid(Grid.AGNI),
        )

        // 1. Slow externalBytesProvider inside overview() must not block lock readers.
        val overviewError = AtomicReference<Throwable?>(null)
        val overviewThread = Thread {
            try {
                val _ = manager.overview()
            } catch (t: Throwable) {
                overviewError.set(t)
            }
        }
        overviewThread.start()
        assertTrue("overview() should reach slow externalBytesProvider", overviewEntered.await(5, TimeUnit.SECONDS))

        val readStartMs = System.nanoTime()
        assertEquals(GridCacheKey.fromGrid(Grid.AGNI), manager.activeGridKey())
        assertEquals(32L * AssetCacheManager.BYTES_PER_MIB, manager.totalLimitBytes())
        assertTrue(manager.isBucketEnabled(CacheBucket.TEXTURES))
        val readElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - readStartMs)
        assertTrue("Lock readers must not block on slow overview() (took ${readElapsedMs}ms)", readElapsedMs < 500L)

        overviewRelease.countDown()
        overviewThread.join(5_000L)
        assertNull(overviewError.get())

        // 2. Slow freeSpaceProvider inside autoPurgeIfNeeded() must not block lock readers.
        blockExternal.set(false)
        blockFreeSpace.set(true)
        val purgeError = AtomicReference<Throwable?>(null)
        val purgeThread = Thread {
            try {
                val _ = manager.autoPurgeIfNeeded(forceSweep = true)
            } catch (t: Throwable) {
                purgeError.set(t)
            }
        }
        purgeThread.start()
        assertTrue("autoPurgeIfNeeded() should reach slow freeSpaceProvider", purgeEntered.await(5, TimeUnit.SECONDS))

        val purgeReadStartMs = System.nanoTime()
        assertEquals(GridCacheKey.fromGrid(Grid.AGNI), manager.activeGridKey())
        assertEquals(32L * AssetCacheManager.BYTES_PER_MIB, manager.totalLimitBytes())
        assertTrue(manager.isBucketEnabled(CacheBucket.GLTF_ASSETS))
        val purgeReadElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - purgeReadStartMs)
        assertTrue(
            "Lock readers must not block on slow autoPurgeIfNeeded() (took ${purgeReadElapsedMs}ms)",
            purgeReadElapsedMs < 500L,
        )

        purgeRelease.countDown()
        purgeThread.join(5_000L)
        assertNull(purgeError.get())
    }

    @Test
    fun benchmarkSteadyStateOverviewAtLeast10xFasterOver2000InactiveGridFiles() {
        val baseDir = File(tempRoot, "benchmark-2000-files")
        val gridsRoot = File(baseDir, AssetCacheManager.GRIDS_DIR_NAME)
        val activeGrid = "active-grid"
        val inactiveGrids = listOf("inactive-grid-1", "inactive-grid-2", "inactive-grid-3")
        val totalFiles = 2_000
        val payload = ByteArray(256) { 0x5A }

        for (i in 0 until totalFiles) {
            val gridName = inactiveGrids[i % inactiveGrids.size]
            val dir = File(File(gridsRoot, gridName), CacheBucket.TEXTURES.dirName).apply { mkdirs() }
            File(dir, "asset_$i.dat").writeBytes(payload)
        }

        val expectedInactiveBytes = totalFiles.toLong() * payload.size
        val iterations = 5

        // Measure "before" baseline: uncached full directory walks across 3 inactive grids.
        val beforeStartNs = System.nanoTime()
        repeat(iterations) {
            val uncachedManager = AssetCacheManager(
                initialRootDir = baseDir,
                initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
                freeSpaceProvider = { 8L * AssetCacheManager.BYTES_PER_GIB },
                initialGridKey = activeGrid,
                eagerScan = false,
            )
            val ov = uncachedManager.overview()
            assertEquals(expectedInactiveBytes, ov.allGridsBytesUsed)
            assertEquals(3, ov.cachedGridCount)
        }
        val beforeElapsedNs = (System.nanoTime() - beforeStartNs).coerceAtLeast(1L)

        // Measure "after": steady-state cached overview() on the same populated multi-grid root.
        val cachedManager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            freeSpaceProvider = { 8L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = activeGrid,
            eagerScan = false,
        )
        // Warm cache once (first background sweep).
        val warm = cachedManager.overview()
        assertEquals(expectedInactiveBytes, warm.allGridsBytesUsed)
        assertEquals(3, warm.cachedGridCount)

        val afterStartNs = System.nanoTime()
        repeat(iterations) {
            val ov = cachedManager.overview()
            assertEquals(expectedInactiveBytes, ov.allGridsBytesUsed)
            assertEquals(3, ov.cachedGridCount)
        }
        val afterElapsedNs = (System.nanoTime() - afterStartNs).coerceAtLeast(1L)

        val speedup = beforeElapsedNs.toDouble() / afterElapsedNs.toDouble()
        assertTrue(
            "Expected >= 10x speedup for steady-state overview() over $totalFiles files " +
                "(before=${beforeElapsedNs / 1_000_000.0}ms, after=${afterElapsedNs / 1_000_000.0}ms, " +
                "speedup=${"%.1f".format(speedup)}x)",
            speedup >= 10.0,
        )
    }
}
