package app.linkpoint.core

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.DiskSpacePolicy
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.cache.GridCacheSummary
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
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
        assertEquals(
            listOf(GridCacheSummary(gridKey = agniKey, bytesUsed = 0L, isActive = true)),
            initial.gridEntries,
        )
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
            assertEquals(
                listOf(
                    GridCacheSummary(gridKey = agniKey, bytesUsed = 1024L, isActive = true),
                    GridCacheSummary(gridKey = osgridKey, bytesUsed = 4096L, isActive = false),
                    GridCacheSummary(gridKey = aditiKey, bytesUsed = 2048L, isActive = false),
                ),
                ov.gridEntries,
            )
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
            assertEquals(
                listOf(
                    GridCacheSummary(gridKey = aditiKey, bytesUsed = 2048L, isActive = true),
                    GridCacheSummary(gridKey = osgridKey, bytesUsed = 4096L, isActive = false),
                    GridCacheSummary(gridKey = agniKey, bytesUsed = 1024L, isActive = false),
                ),
                ov.gridEntries,
            )
        }
        assertEquals("switchGrid() should trigger a single rescan of the 2 inactive grids", 4, walkCount.get())

        // clearGrid() on an inactive grid invalidates the cached summary and updates counts.
        manager.clearGrid(osgridKey)
        repeat(3) {
            val ov = manager.overview()
            assertEquals(2048L, ov.totalBytesUsed)
            assertEquals(2048L + 1024L, ov.allGridsBytesUsed)
            assertEquals(2, ov.cachedGridCount)
            assertEquals(
                listOf(
                    GridCacheSummary(gridKey = aditiKey, bytesUsed = 2048L, isActive = true),
                    GridCacheSummary(gridKey = agniKey, bytesUsed = 1024L, isActive = false),
                ),
                ov.gridEntries,
            )
        }
        assertEquals("clearGrid() should trigger a single rescan of remaining 1 inactive grid", 5, walkCount.get())

        // clearAllGrids() invalidates the cached summary and removes remaining inactive grids.
        manager.clearAllGrids()
        repeat(2) {
            val ov = manager.overview()
            assertEquals(0L, ov.totalBytesUsed)
            assertEquals(0L, ov.allGridsBytesUsed)
            assertEquals(1, ov.cachedGridCount)
            assertEquals(
                listOf(GridCacheSummary(gridKey = aditiKey, bytesUsed = 0L, isActive = true)),
                ov.gridEntries,
            )
        }
        assertEquals("No inactive grids remain after clearAllGrids()", 5, walkCount.get())

        // configureLocation() invalidates cached summary for a new root containing an inactive grid.
        val newBaseDir = File(tempRoot, "relocated-root")
        val relocatedInactiveDir = File(File(newBaseDir, AssetCacheManager.GRIDS_DIR_NAME), agniKey).apply { mkdirs() }
        File(relocatedInactiveDir, "preseeded.dat").writeBytes(ByteArray(3072) { 7 })
        val relocateNoClear = manager.configureLocation(newBaseDir, isExternal = true, clearOldLocation = false)
        assertTrue(relocateNoClear.changed)
        assertTrue(relocateNoClear.cleanupWarnings.isEmpty())
        repeat(2) {
            val ov = manager.overview()
            assertEquals(0L, ov.totalBytesUsed)
            assertEquals(3072L, ov.allGridsBytesUsed)
            assertEquals(1, ov.cachedGridCount)
            assertEquals(
                listOf(
                    GridCacheSummary(gridKey = aditiKey, bytesUsed = 0L, isActive = true),
                    GridCacheSummary(gridKey = agniKey, bytesUsed = 3072L, isActive = false),
                ),
                ov.gridEntries,
            )
        }
        assertEquals("configureLocation() should rescan inactive grids in new root once", 6, walkCount.get())
    }

    @Test
    fun clearGridOnActiveGridLeavesInactiveGridDirectoriesUntouched() {
        val baseDir = File(tempRoot, "clear-active-grid")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
        val kitelyKey = GridCacheKey.fromGrid(Grid.KITELY)

        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
        )
        manager.textures.putImmediate("agni-tex", ByteArray(2048) { 1 })
        assertTrue(manager.switchGrid(osgridKey))
        manager.textures.putImmediate("osgrid-tex", ByteArray(4096) { 2 })
        assertTrue(manager.switchGrid(kitelyKey))
        manager.textures.putImmediate("kitely-tex", ByteArray(1024) { 3 })
        assertTrue(manager.switchGrid(agniKey))

        // Clearing active grid empties active cache while preserving both inactive grids.
        manager.clearGrid(agniKey)
        val ov = manager.overview()
        assertEquals(0L, ov.totalBytesUsed)
        assertEquals(4096L + 1024L, ov.allGridsBytesUsed)
        assertEquals(
            listOf(
                GridCacheSummary(gridKey = agniKey, bytesUsed = 0L, isActive = true),
                GridCacheSummary(gridKey = osgridKey, bytesUsed = 4096L, isActive = false),
                GridCacheSummary(gridKey = kitelyKey, bytesUsed = 1024L, isActive = false),
            ),
            ov.gridEntries,
        )
        assertTrue(manager.gridDirectory(osgridKey).exists())
        assertTrue(manager.gridDirectory(kitelyKey).exists())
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
    fun steadyStateOverviewReusesCachedInactiveGridSummaryOver2000InactiveGridFiles() {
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

        // Uncached: every fresh manager must scan each inactive grid directory exactly
        // once per overview() (counted through the directory-size provider seam).
        repeat(iterations) {
            val uncachedManager = AssetCacheManager(
                initialRootDir = baseDir,
                initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
                freeSpaceProvider = { 8L * AssetCacheManager.BYTES_PER_GIB },
                initialGridKey = activeGrid,
                eagerScan = false,
            )
            val scanCount = AtomicInteger(0)
            val realSizeProvider = uncachedManager.inactiveGridDirectorySizeProvider
            uncachedManager.inactiveGridDirectorySizeProvider = { dir ->
                scanCount.incrementAndGet()
                realSizeProvider(dir)
            }
            val ov = uncachedManager.overview()
            assertEquals(expectedInactiveBytes, ov.allGridsBytesUsed)
            assertEquals(3, ov.cachedGridCount)
            assertEquals(
                "Fresh manager must scan each inactive grid exactly once",
                inactiveGrids.size,
                scanCount.get(),
            )
        }

        // Steady state: warm the cached summary once (one scan per inactive grid), then
        // repeated overview() over the same 2,000 files must reuse it with zero rescans.
        // Zero directory walks is the structural property the former >=10x nanoTime
        // speedup sample approximated, and it holds on every runner.
        val cachedManager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            freeSpaceProvider = { 8L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = activeGrid,
            eagerScan = false,
        )
        val cachedScanCount = AtomicInteger(0)
        val realCachedSizeProvider = cachedManager.inactiveGridDirectorySizeProvider
        cachedManager.inactiveGridDirectorySizeProvider = { dir ->
            cachedScanCount.incrementAndGet()
            realCachedSizeProvider(dir)
        }
        val warm = cachedManager.overview()
        assertEquals(expectedInactiveBytes, warm.allGridsBytesUsed)
        assertEquals(3, warm.cachedGridCount)
        assertEquals(
            "Warm overview must scan each inactive grid exactly once",
            inactiveGrids.size,
            cachedScanCount.get(),
        )

        cachedScanCount.set(0)
        repeat(iterations) {
            val ov = cachedManager.overview()
            assertEquals(expectedInactiveBytes, ov.allGridsBytesUsed)
            assertEquals(3, ov.cachedGridCount)
        }
        assertEquals(
            "Steady-state overview() must not rescan inactive grid directories",
            0,
            cachedScanCount.get(),
        )
    }

    @Test
    fun clearAllClearBucketAndClearGridDoNotBlockReadersDuringSlowExternalClearer() {
        val baseDir = File(tempRoot, "clear-offlock-external")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val clearEntered = AtomicReference(CountDownLatch(1))
        val clearRelease = AtomicReference(CountDownLatch(1))
        val blockClear = AtomicBoolean(false)

        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 32L * AssetCacheManager.BYTES_PER_MIB,
            externalClearer = { bucket ->
                if (bucket == CacheBucket.STREAMING && blockClear.get()) {
                    clearEntered.get().countDown()
                    val _ = clearRelease.get().await(5, TimeUnit.SECONDS)
                }
            },
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
        )
        manager.textures.putImmediate("tex-1", ByteArray(1024) { 1 })

        fun assertReadersDoNotBlockDuring(label: String, action: () -> Unit) {
            clearEntered.set(CountDownLatch(1))
            clearRelease.set(CountDownLatch(1))
            blockClear.set(true)

            val workerError = AtomicReference<Throwable?>(null)
            val worker = Thread {
                try {
                    action()
                } catch (t: Throwable) {
                    workerError.set(t)
                }
            }
            worker.start()
            assertTrue("$label should reach slow externalClearer", clearEntered.get().await(5, TimeUnit.SECONDS))

            val startNs = System.nanoTime()
            assertEquals(agniKey, manager.activeGridKey())
            val initial = manager.initialOverview()
            assertEquals(agniKey, initial.activeGridKey)
            val ov = manager.overview()
            assertEquals(agniKey, ov.activeGridKey)
            val elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
            assertTrue(
                "Readers must not stall during $label (took ${elapsedMs}ms)",
                elapsedMs < 500L,
            )

            clearRelease.get().countDown()
            worker.join(5_000L)
            blockClear.set(false)
            assertNull("$label failed: ${workerError.get()}", workerError.get())
        }

        assertReadersDoNotBlockDuring("clearAll") { manager.clearAll() }
        assertReadersDoNotBlockDuring("clearBucket") { manager.clearBucket(CacheBucket.STREAMING) }
        assertReadersDoNotBlockDuring("clearGrid(active)") { manager.clearGrid(agniKey) }
    }

    @Test
    fun switchGridConfigureLocationAndClearGridDoNotStallReadersOverLargeBuckets() {
        val baseDir = File(tempRoot, "large-bucket-offlock")
        val relocatedDir = File(tempRoot, "large-bucket-relocated")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val aditiKey = GridCacheKey.fromGrid(Grid.ADITI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)

        val filesPerGrid = 1_500
        val payload = ByteArray(128) { 0x42 }
        val gridsRoot = File(baseDir, AssetCacheManager.GRIDS_DIR_NAME)
        for (gridKey in listOf(agniKey, aditiKey, osgridKey)) {
            val texDir = File(File(gridsRoot, gridKey), CacheBucket.TEXTURES.dirName).apply { mkdirs() }
            for (i in 0 until filesPerGrid) {
                File(texDir, "asset_$i.dat").writeBytes(payload)
            }
        }

        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            freeSpaceProvider = { 8L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
        )

        fun assertReadersStayUnstalledDuring(label: String, mutation: () -> Unit) {
            val started = CountDownLatch(1)
            val done = AtomicBoolean(false)
            val maxActiveKeyNs = AtomicLong(0L)
            val maxInitialOverviewNs = AtomicLong(0L)
            val sampleCount = AtomicInteger(0)
            val readerError = AtomicReference<Throwable?>(null)

            val reader = Thread {
                try {
                    started.countDown()
                    while (!done.get()) {
                        val t0 = System.nanoTime()
                        val key = manager.activeGridKey()
                        val d0 = System.nanoTime() - t0
                        assertTrue(key.isNotEmpty())
                        maxActiveKeyNs.accumulateAndGet(d0, ::maxOf)

                        val t1 = System.nanoTime()
                        val initOv = manager.initialOverview()
                        val d1 = System.nanoTime() - t1
                        assertTrue(initOv.activeGridKey.isNotEmpty())
                        maxInitialOverviewNs.accumulateAndGet(d1, ::maxOf)

                        sampleCount.incrementAndGet()
                    }
                } catch (t: Throwable) {
                    readerError.set(t)
                }
            }
            reader.start()
            assertTrue("Reader thread should start before $label", started.await(5, TimeUnit.SECONDS))

            try {
                mutation()
            } finally {
                done.set(true)
                reader.join(5_000L)
            }

            assertNull("Reader failed during $label: ${readerError.get()}", readerError.get())
            assertTrue("Expected concurrent reader samples during $label", sampleCount.get() > 0)
            val maxActiveKeyMs = maxActiveKeyNs.get() / 1_000_000.0
            val maxInitialMs = maxInitialOverviewNs.get() / 1_000_000.0
            assertTrue(
                "activeGridKey() stalled during $label (max=${"%.2f".format(maxActiveKeyMs)}ms)",
                maxActiveKeyMs < 500.0,
            )
            assertTrue(
                "initialOverview() stalled during $label (max=${"%.2f".format(maxInitialMs)}ms)",
                maxInitialMs < 500.0,
            )
        }

        assertReadersStayUnstalledDuring("switchGrid") {
            assertTrue(manager.switchGrid(aditiKey))
        }
        assertEquals(aditiKey, manager.activeGridKey())

        assertReadersStayUnstalledDuring("clearGrid(inactive)") {
            manager.clearGrid(osgridKey)
        }
        assertFalse(manager.gridDirectory(osgridKey).exists())

        assertReadersStayUnstalledDuring("configureLocation") {
            val result = manager.configureLocation(relocatedDir, isExternal = true, clearOldLocation = true)
            assertTrue(result.changed)
        }
        assertEquals(relocatedDir.absolutePath, manager.baseRootDirectory().absolutePath)
        assertFalse(baseDir.exists())

        val postRelocate = manager.overview()
        assertEquals(aditiKey, postRelocate.activeGridKey)
        assertEquals(0L, postRelocate.totalBytesUsed)
        assertEquals(0L, postRelocate.allGridsBytesUsed)
    }
}
