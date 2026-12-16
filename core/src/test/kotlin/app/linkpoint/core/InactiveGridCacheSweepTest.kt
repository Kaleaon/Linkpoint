package app.linkpoint.core

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.BackgroundAssetCacheEngine
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.DiskSpacePolicy
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.cache.PurgeReason
import app.linkpoint.core.cache.PurgeResult
import app.linkpoint.core.login.Grid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

class InactiveGridCacheSweepTest {

    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("linkpoint-inactive-grid-sweep-test").toFile()
    }

    @After
    fun tearDown() {
        val _ = tempRoot.deleteRecursively()
    }

    @Test
    fun autoPurgeRemovesStaleInactiveFilesAndAtomicAuxiliaryDirsWithoutTouchingActiveGrid() {
        val baseDir = File(tempRoot, "stale-inactive")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val aditiKey = GridCacheKey.fromGrid(Grid.ADITI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
        val now = 20_000_000L
        val staleTime = now - 120_000L
        val olderStaleTime = now - 240_000L
        val freshTime = now - 5_000L

        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 1024L,
                highWaterRatio = 0.90f,
                lowWaterRatio = 0.75f,
                maxAssetAgeMs = 60_000L,
                autoPurgeEnabled = true,
            ),
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
        )

        // Active grid (Agni): fresh asset that must remain untouched.
        val activePayload = ByteArray(4096) { 0x11 }
        manager.textures.putImmediate("active-tex", activePayload, timestampMs = freshTime)

        // Inactive grid 1 (Aditi): ALL files are stale -> entire grid directory should be evicted & removed.
        val aditiDir = manager.gridDirectory(aditiKey)
        val aditiTex = writeFile(File(aditiDir, "${CacheBucket.TEXTURES.dirName}/tex_stale.dat"), 2000, staleTime)
        val aditiDl = writeFile(File(aditiDir, "${CacheBucket.DOWNLOADS.dirName}/dl_stale.dat"), 1500, staleTime)
        val aditiStage = writeFile(File(aditiDir, "sound_stage/staged_stale.ogg"), 1200, staleTime)
        val aditiStreamDir = File(aditiDir, CacheBucket.STREAMING.dirName)
        val _ = writeFile(File(aditiStreamDir, "cached_content_index.exi"), 500, olderStaleTime)
        val _ = writeFile(File(aditiStreamDir, "0/chunk.exo"), 3000, staleTime)
        val aditiHttpDir = File(aditiDir, "downloads_http")
        val _ = writeFile(File(aditiHttpDir, "journal"), 400, olderStaleTime)
        val _ = writeFile(File(aditiHttpDir, "entry.0"), 1600, staleTime)
        val aditiCoilDir = File(aditiDir, "downloads_coil")
        val _ = writeFile(File(aditiCoilDir, "journal"), 300, olderStaleTime)
        val _ = writeFile(File(aditiCoilDir, "img.0"), 1700, staleTime)

        // Inactive grid 2 (OSgrid): streaming has one stale journal + one fresh chunk (must stay intact as an atomic unit),
        // while a stale download file should be removed.
        val osgridDir = manager.gridDirectory(osgridKey)
        val osgridStaleDl = writeFile(File(osgridDir, "${CacheBucket.DOWNLOADS.dirName}/old.dat"), 1000, staleTime)
        val osgridStreamDir = File(osgridDir, CacheBucket.STREAMING.dirName)
        val osgridStreamOldJournal = writeFile(File(osgridStreamDir, "cached_content_index.exi"), 600, olderStaleTime)
        val osgridStreamFreshChunk = writeFile(File(osgridStreamDir, "chunk_fresh.exo"), 2400, freshTime)

        val expectedRemovedFiles = 1 + 1 + 1 + 2 + 2 + 2 + 1 // 10 files total
        val expectedFreedBytes = 2000L + 1500L + 1200L + 500L + 3000L + 400L + 1600L + 300L + 1700L + 1000L

        val summary = manager.autoPurgeIfNeeded(nowMs = now)
        assertEquals(PurgeReason.STALE_AGE, summary.reason)
        assertEquals(expectedRemovedFiles, summary.filesRemoved)
        assertEquals(expectedFreedBytes, summary.bytesFreed)

        // Active grid is untouched.
        assertArrayEquals(activePayload, manager.textures.get("active-tex"))

        // Aditi's stale files, atomic dirs, empty subdirs, and empty grid dir are all removed.
        assertFalse(aditiTex.exists())
        assertFalse(aditiDl.exists())
        assertFalse(aditiStage.exists())
        assertFalse(aditiStreamDir.exists())
        assertFalse(aditiHttpDir.exists())
        assertFalse(aditiCoilDir.exists())
        assertFalse("Empty inactive grid directory should be removed", aditiDir.exists())

        // OSgrid's stale download is removed, but its streaming dir stays completely intact (including older journal file).
        assertFalse(osgridStaleDl.exists())
        assertFalse(File(osgridDir, CacheBucket.DOWNLOADS.dirName).exists())
        assertTrue("Atomic streaming dir with fresh file must stay intact", osgridStreamDir.exists())
        assertTrue("Individual older file inside non-stale atomic dir must never be deleted", osgridStreamOldJournal.exists())
        assertTrue(osgridStreamFreshChunk.exists())
        assertTrue(osgridDir.exists())

        // Overview reflects updated totals and purge accounting.
        val overview = manager.overview()
        assertEquals(expectedRemovedFiles, overview.totalAutoPurgedFiles)
        assertEquals(expectedFreedBytes, overview.totalAutoPurgedBytes)
        assertEquals(4096L, overview.totalBytesUsed)
        assertEquals(4096L + 600L + 2400L, overview.allGridsBytesUsed)
        assertEquals(2, overview.cachedGridCount)
    }

    @Test
    fun autoPurgeUnderLowDiskSpaceEvictsInactiveGridsBeforeActiveBucketsInPriorityOrder() {
        val baseDir = File(tempRoot, "low-disk-inactive-first")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val aditiKey = GridCacheKey.fromGrid(Grid.ADITI)
        val now = 5_000_000L

        // Free space = 10 KiB, minFreeDiskBytes = 24 KiB -> headroom = 4 KiB -> bytesNeeded = 18 KiB.
        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 512L * 1024L,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 24L * 1024L,
                highWaterRatio = 0.90f,
                lowWaterRatio = 0.75f,
                maxAssetAgeMs = 0L,
                autoPurgeEnabled = true,
            ),
            freeSpaceProvider = { 10L * 1024L },
            initialGridKey = agniKey,
        )

        // Seed active grid (Agni) with low-priority downloads and high-priority glTF.
        manager.downloads.putImmediate("active-dl", ByteArray(8 * 1024) { 1 }, timestampMs = now - 50_000L)
        manager.gltfAssets.putImmediate("active-gltf", ByteArray(8 * 1024) { 2 }, timestampMs = now - 10_000L)

        // Seed inactive grid (Aditi) with 24 KiB across priorities:
        // downloads (0, 6 KiB), sound_stage (1, 6 KiB), streaming atomic dir (2, 6 KiB), textures (4, 6 KiB).
        val aditiDir = manager.gridDirectory(aditiKey)
        val inactiveDlOld = writeFile(File(aditiDir, "${CacheBucket.DOWNLOADS.dirName}/dl_old.dat"), 3 * 1024, now - 40_000L)
        val inactiveDlNew = writeFile(File(aditiDir, "${CacheBucket.DOWNLOADS.dirName}/dl_new.dat"), 3 * 1024, now - 20_000L)
        val inactiveStage = writeFile(File(aditiDir, "sound_stage/snd.ogg"), 6 * 1024, now - 30_000L)
        val inactiveStreamDir = File(aditiDir, CacheBucket.STREAMING.dirName)
        val _ = writeFile(File(inactiveStreamDir, "journal"), 2 * 1024, now - 35_000L)
        val _ = writeFile(File(inactiveStreamDir, "seg.exo"), 4 * 1024, now - 25_000L)
        val inactiveTex = writeFile(File(aditiDir, "${CacheBucket.TEXTURES.dirName}/tex.dat"), 6 * 1024, now - 60_000L)

        val summary = manager.autoPurgeIfNeeded(nowMs = now)
        assertEquals(PurgeReason.LOW_DISK_SPACE, summary.reason)
        assertFalse(summary.diskPressureActive)
        assertEquals(18L * 1024L, summary.bytesFreed)
        assertEquals(5, summary.filesRemoved) // 2 downloads + 1 sound_stage + 2 streaming files

        // Lower-priority inactive caches (downloads, sound_stage, streaming) were evicted first.
        assertFalse(inactiveDlOld.exists())
        assertFalse(inactiveDlNew.exists())
        assertFalse(inactiveStage.exists())
        assertFalse(inactiveStreamDir.exists())
        // Higher-priority inactive texture survived because 18 KiB deficit was already satisfied.
        assertTrue(inactiveTex.exists())

        // Active grid buckets were not touched at all!
        assertNotNull("Active downloads must survive while inactive grids satisfy deficit", manager.downloads.get("active-dl"))
        assertNotNull("Active glTF must survive", manager.gltfAssets.get("active-gltf"))
    }

    @Test
    fun autoPurgeAboveHighWaterRatioTrimsInactiveGridsBeforeActiveBuckets() {
        val baseDir = File(tempRoot, "high-water-inactive-first")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val aditiKey = GridCacheKey.fromGrid(Grid.ADITI)
        val now = 10_000_000L

        // Total limit = 100 KB, highWater = 80 KB, lowWater = 50 KB.
        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 100_000L,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 1024L,
                highWaterRatio = 0.80f,
                lowWaterRatio = 0.50f,
                maxAssetAgeMs = 0L,
                autoPurgeEnabled = true,
            ),
            freeSpaceProvider = { 500L * 1024L * 1024L },
            initialGridKey = agniKey,
        )
        manager.setBucketEnabled(CacheBucket.STREAMING, false)

        // Active grid uses 40 KB (well below 80 KB high-water on its own).
        manager.textures.putImmediate("active-t1", ByteArray(25_000) { 1 }, timestampMs = now - 5_000L)
        manager.gltfAssets.putImmediate("active-g1", ByteArray(15_000) { 2 }, timestampMs = now - 4_000L)

        // Inactive grid uses 50 KB -> combined allGridsTotalBytesUsed = 90 KB (> 80 KB high-water).
        val aditiDir = manager.gridDirectory(aditiKey)
        val inactiveDl = writeFile(File(aditiDir, "${CacheBucket.DOWNLOADS.dirName}/d1.dat"), 20_000, now - 3_000L)
        val inactiveSounds = writeFile(File(aditiDir, "${CacheBucket.SOUNDS.dirName}/s1.dat"), 20_000, now - 2_000L)
        val inactiveTex = writeFile(File(aditiDir, "${CacheBucket.TEXTURES.dirName}/t1.dat"), 10_000, now - 1_000L)

        assertEquals(90_000L, manager.allGridsTotalBytesUsed())

        val summary = manager.autoPurgeIfNeeded(nowMs = now)
        assertEquals(PurgeReason.CACHE_HIGH_WATER, summary.reason)
        assertEquals(2, summary.filesRemoved)
        assertEquals(40_000L, summary.bytesFreed)

        // Total usage across all grids is now at low-water (50 KB), and active grid was untouched.
        assertEquals(50_000L, manager.allGridsTotalBytesUsed())
        assertFalse(inactiveDl.exists())
        assertFalse(inactiveSounds.exists())
        assertTrue(inactiveTex.exists())
        assertNotNull(manager.textures.get("active-t1"))
        assertNotNull(manager.gltfAssets.get("active-g1"))
    }

    @Test
    fun enforceGlobalBudgetReducesAllGridsTotalBytesUsedByTrimmingInactiveGridsFirst() {
        val baseDir = File(tempRoot, "enforce-global-budget")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val aditiKey = GridCacheKey.fromGrid(Grid.ADITI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
        val now = 15_000_000L

        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 200_000L,
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
        )
        manager.setBucketEnabled(CacheBucket.STREAMING, false)

        // Active grid: 20 KB textures + 10 KB glTF = 30 KB.
        manager.textures.putImmediate("active-tex", ByteArray(20_000) { 1 }, timestampMs = now - 1_000L)
        manager.gltfAssets.putImmediate("active-gltf", ByteArray(10_000) { 2 }, timestampMs = now - 1_000L)

        // Inactive grid 1 (Aditi): 30 KB in downloads_http atomic dir + 20 KB in textures = 50 KB.
        val aditiDir = manager.gridDirectory(aditiKey)
        val aditiHttpDir = File(aditiDir, "downloads_http")
        val _ = writeFile(File(aditiHttpDir, "journal"), 10_000, now - 10_000L)
        val _ = writeFile(File(aditiHttpDir, "body.0"), 20_000, now - 9_000L)
        val aditiTex = writeFile(File(aditiDir, "${CacheBucket.TEXTURES.dirName}/tex.dat"), 20_000, now - 8_000L)

        // Inactive grid 2 (OSgrid): 40 KB in downloads_coil atomic dir.
        val osgridDir = manager.gridDirectory(osgridKey)
        val osgridCoilDir = File(osgridDir, "downloads_coil")
        val _ = writeFile(File(osgridCoilDir, "journal"), 10_000, now - 20_000L)
        val _ = writeFile(File(osgridCoilDir, "img.0"), 30_000, now - 15_000L)

        // Warm overview cache before lowering limit.
        val before = manager.overview()
        assertEquals(30_000L, before.totalBytesUsed)
        assertEquals(120_000L, before.allGridsBytesUsed)
        assertEquals(3, before.cachedGridCount)

        // User lowers total limit from 200 KB to 60 KB (active 30 KB fits within bucket shares).
        manager.setTotalLimitBytes(60_000L)
        manager.enforceGlobalBudget()

        assertTrue(
            "Expected allGridsTotalBytesUsed (${manager.allGridsTotalBytesUsed()}) <= 60_000",
            manager.allGridsTotalBytesUsed() <= 60_000L,
        )
        // Atomic download caches (priority 0) were evicted first; OSgrid was completely emptied and removed.
        assertFalse(osgridCoilDir.exists())
        assertFalse("Emptied OSgrid directory should be removed", osgridDir.exists())
        assertFalse(aditiHttpDir.exists())
        assertTrue("Aditi texture (20 KB) should survive because 30 KB active + 20 KB Aditi <= 60 KB", aditiTex.exists())
        assertNotNull("Active textures must survive", manager.textures.get("active-tex"))
        assertNotNull("Active glTF must survive", manager.gltfAssets.get("active-gltf"))

        val after = manager.overview()
        assertEquals(50_000L, after.allGridsBytesUsed)
        assertEquals(2, after.cachedGridCount)
    }

    @Test
    fun concurrentSwitchGridAndAutoPurgeProtectsNewlyActiveGridAndDoesNotBlockLockReaders() {
        val baseDir = File(tempRoot, "concurrent-switch-grid")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val aditiKey = GridCacheKey.fromGrid(Grid.ADITI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
        val now = 30_000_000L

        // Total limit = 100 KB, highWater = 80 KB, lowWater = 50 KB.
        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 100_000L,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 1024L,
                highWaterRatio = 0.80f,
                lowWaterRatio = 0.50f,
                maxAssetAgeMs = 0L,
                autoPurgeEnabled = true,
            ),
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
        )
        manager.setBucketEnabled(CacheBucket.STREAMING, false)

        // Seed Aditi (currently inactive) with oldest priority-0 download (fits within downloads bucket limit),
        // streaming atomic dir, and textures so it is visited first by purgeInactiveGrids.
        val aditiDir = manager.gridDirectory(aditiKey)
        val aditiDl = writeFile(File(aditiDir, "${CacheBucket.DOWNLOADS.dirName}/dl.dat"), 2_000, now - 100_000L)
        val aditiStreamDir = File(aditiDir, CacheBucket.STREAMING.dirName)
        val aditiStreamFile = writeFile(File(aditiStreamDir, "seg.exo"), 20_000, now - 90_000L)
        val aditiTex = writeFile(File(aditiDir, "${CacheBucket.TEXTURES.dirName}/tex.dat"), 18_000, now - 80_000L)

        // Seed OSgrid (also inactive) with enough downloads to satisfy the high-water overflow (40 KB)
        // once Aditi becomes active and is skipped.
        val osgridDir = manager.gridDirectory(osgridKey)
        val osgridDl = writeFile(File(osgridDir, "${CacheBucket.DOWNLOADS.dirName}/os_dl.dat"), 50_000, now - 50_000L)

        val hookEntered = CountDownLatch(1)
        val hookRelease = CountDownLatch(1)
        val pausedOnce = AtomicBoolean(false)
        manager.beforeInactiveGridDeleteHook = { gridKey, _ ->
            if (gridKey == aditiKey && pausedOnce.compareAndSet(false, true)) {
                hookEntered.countDown()
                val _ = hookRelease.await(5, TimeUnit.SECONDS)
            }
        }

        val purgeError = AtomicReference<Throwable?>(null)
        val purgeThread = Thread {
            try {
                val _ = manager.autoPurgeIfNeeded(nowMs = now)
            } catch (t: Throwable) {
                purgeError.set(t)
            }
        }
        purgeThread.start()
        assertTrue("autoPurgeIfNeeded should pause in beforeInactiveGridDeleteHook", hookEntered.await(5, TimeUnit.SECONDS))

        // While autoPurgeIfNeeded is paused off-lock, lock readers must not block.
        val readStartNs = System.nanoTime()
        assertEquals(agniKey, manager.activeGridKey())
        assertEquals(100_000L, manager.totalLimitBytes())
        assertTrue(manager.isBucketEnabled(CacheBucket.TEXTURES))
        val readElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - readStartNs)
        assertTrue("Lock readers must not block during inactive-grid sweep (took ${readElapsedMs}ms)", readElapsedMs < 500L)

        // Switch active grid to Aditi while the sweep is mid-flight!
        assertTrue(manager.switchGrid(aditiKey))

        // Resume the sweep and verify Aditi's files were skipped and survived intact while OSgrid was trimmed.
        hookRelease.countDown()
        purgeThread.join(5_000L)
        assertNull(purgeError.get())

        assertTrue("Newly active grid's download file must survive concurrent sweep", aditiDl.exists())
        assertTrue("Newly active grid's streaming file must survive concurrent sweep", aditiStreamFile.exists())
        assertTrue("Newly active grid's texture file must survive concurrent sweep", aditiTex.exists())
        assertTrue(aditiDir.exists())
        assertFalse("Remaining inactive grid (OSgrid) should be trimmed instead", osgridDl.exists())
    }

    @Test
    fun activeEvictionSerializesWithSwitchConfigureLocationAndClearGridWithoutBlockingLockReaders() {
        val baseDir = File(tempRoot, "active-eviction-serialization")
        val relocatedDir = File(tempRoot, "active-eviction-relocated")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val aditiKey = GridCacheKey.fromGrid(Grid.ADITI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
        val now = 40_000_000L

        val reclaimEntered = CountDownLatch(1)
        val reclaimRelease = CountDownLatch(1)
        val pausedOnce = AtomicBoolean(false)

        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 100_000L,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 1024L,
                highWaterRatio = 0.70f,
                lowWaterRatio = 0.50f,
                maxAssetAgeMs = 60_000L,
                autoPurgeEnabled = true,
            ),
            externalReclaimer = { bucket, _ ->
                if (bucket == CacheBucket.DOWNLOADS && pausedOnce.compareAndSet(false, true)) {
                    reclaimEntered.countDown()
                    val _ = reclaimRelease.await(5, TimeUnit.SECONDS)
                }
                PurgeResult()
            },
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
        )
        manager.setBucketEnabled(CacheBucket.STREAMING, false)

        // Populate active grid above high-water (70 KB) within per-bucket limits so
        // reclaimExternalBuckets and purgeOldestAcrossBuckets run.
        assertTrue(manager.downloads.putImmediate("active-dl-old", ByteArray(2_000) { 1 }, timestampMs = now - 120_000L))
        assertTrue(manager.textures.putImmediate("active-tex-1", ByteArray(20_000) { 2 }, timestampMs = now - 10_000L))
        assertTrue(manager.textures.putImmediate("active-tex-2", ByteArray(20_000) { 3 }, timestampMs = now - 5_000L))
        assertTrue(manager.meshesAssets.putImmediate("active-mesh-1", ByteArray(20_000) { 4 }, timestampMs = now - 4_000L))
        assertTrue(manager.gltfAssets.putImmediate("active-gltf-1", ByteArray(15_000) { 5 }, timestampMs = now - 3_000L))

        // Also seed an inactive grid so deleteInactiveUnit runs in the same sweep.
        val osgridDir = manager.gridDirectory(osgridKey)
        val _ = writeFile(File(osgridDir, "${CacheBucket.DOWNLOADS.dirName}/os_stale.dat"), 2_000, now - 120_000L)

        val purgeError = AtomicReference<Throwable?>(null)
        val purgeThread = Thread {
            try {
                val _ = manager.autoPurgeIfNeeded(nowMs = now, forceSweep = true)
            } catch (t: Throwable) {
                purgeError.set(t)
            }
        }
        purgeThread.start()
        assertTrue(
            "autoPurgeIfNeeded should pause inside externalReclaimer under mutationLock",
            reclaimEntered.await(5, TimeUnit.SECONDS),
        )

        // Lock readers must remain non-blocking even while purgeLock -> mutationLock are both held.
        assertEquals(agniKey, manager.activeGridKey())
        assertEquals(100_000L, manager.totalLimitBytes())
        assertTrue(manager.isBucketEnabled(CacheBucket.TEXTURES))

        // Concurrent switchGrid must wait on mutationLock until reclaimExternalBuckets releases it.
        val switchDone = CountDownLatch(1)
        val switchError = AtomicReference<Throwable?>(null)
        val switchThread = Thread {
            try {
                val _ = manager.switchGrid(aditiKey)
            } catch (t: Throwable) {
                switchError.set(t)
            } finally {
                switchDone.countDown()
            }
        }
        switchThread.start()
        assertFalse(
            "switchGrid must wait on mutationLock while autoPurgeIfNeeded holds it",
            switchDone.await(150, TimeUnit.MILLISECONDS),
        )

        reclaimRelease.countDown()
        purgeThread.join(5_000L)
        switchThread.join(5_000L)
        assertNull(purgeError.get())
        assertNull(switchError.get())
        assertEquals(aditiKey, manager.activeGridKey())

        // Stress concurrent autoPurgeIfNeeded against switchGrid, configureLocation, and clearGrid.
        val errors = AtomicReference<Throwable?>(null)
        val stressStart = CountDownLatch(1)
        val purger = Thread {
            try {
                val _ = stressStart.await(5, TimeUnit.SECONDS)
                repeat(12) { idx ->
                    val _ = manager.autoPurgeIfNeeded(nowMs = now + idx * 1_000L, forceSweep = true)
                }
            } catch (t: Throwable) {
                val _ = errors.compareAndSet(null, t)
            }
        }
        val mutator = Thread {
            try {
                val _ = stressStart.await(5, TimeUnit.SECONDS)
                val _ = manager.switchGrid(agniKey)
                manager.clearGrid(osgridKey)
                val _ = manager.configureLocation(relocatedDir, isExternal = true, clearOldLocation = true)
                val _ = manager.switchGrid(aditiKey)
                manager.clearGrid(agniKey)
            } catch (t: Throwable) {
                val _ = errors.compareAndSet(null, t)
            }
        }
        purger.start()
        mutator.start()
        stressStart.countDown()
        purger.join(10_000L)
        mutator.join(10_000L)
        assertNull("Concurrent purge and mutations must not throw or deadlock", errors.get())
        assertEquals(aditiKey, manager.activeGridKey())
        assertEquals(relocatedDir.absolutePath, manager.baseRootDirectory().absolutePath)
    }

    @Test
    fun backgroundAssetCacheEngineSerializesSweepsWithSweepMutexAndSupportsLockedMaintenance() = runBlocking {
        val baseDir = File(tempRoot, "bg-sweep-mutex")
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val manager = AssetCacheManager(
            initialRootDir = baseDir,
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
        )
        val mutex = Mutex()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val engine = BackgroundAssetCacheEngine(
            cacheManager = manager,
            scope = scope,
            sweepMutex = mutex,
        )
        try {
            val lockedMaintenanceRan = CompletableDeferred<Unit>()
            val externalMaintenanceDone = CompletableDeferred<Unit>()

            mutex.withLock {
                // Calling runMaintenanceNow() while sweepMutex is held must wait rather than run concurrently.
                val _ = scope.launch {
                    val _ = engine.runMaintenanceNow(forceSweep = true)
                    externalMaintenanceDone.complete(Unit)
                }
                // Calling runMaintenanceNowLocked() while already holding sweepMutex must complete without deadlocking.
                val _ = withTimeout(5_000L) {
                    engine.runMaintenanceNowLocked(forceSweep = true)
                }
                lockedMaintenanceRan.complete(Unit)
                assertFalse(
                    "runMaintenanceNow must remain suspended while sweepMutex is held",
                    externalMaintenanceDone.isCompleted,
                )
            }

            withTimeout(5_000L) {
                lockedMaintenanceRan.await()
                externalMaintenanceDone.await()
            }
        } finally {
            engine.stop()
            scope.cancel()
        }
    }

    private fun writeFile(file: File, sizeBytes: Int, lastModifiedMs: Long): File {
        file.parentFile?.mkdirs()
        file.writeBytes(ByteArray(sizeBytes) { 0x33 })
        assertTrue("Failed to set lastModified on ${file.path}", file.setLastModified(lastModifiedMs))
        return file
    }
}
