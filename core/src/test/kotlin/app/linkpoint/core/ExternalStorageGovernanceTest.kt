package app.linkpoint.core

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.DiskSpacePolicy
import app.linkpoint.core.cache.ExternalStorageClearLifecycle
import app.linkpoint.core.cache.ExternalStorageContributor
import app.linkpoint.core.cache.ExternalStorageSnapshot
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.cache.PurgeReason
import app.linkpoint.core.cache.PurgeResult
import app.linkpoint.core.login.Grid
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

class ExternalStorageGovernanceTest {

    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("linkpoint-ext-storage-gov-test").toFile()
    }

    @After
    fun tearDown() {
        val _ = tempRoot.deleteRecursively()
    }

    @Test
    fun initialOverviewDoesNotInvokeExternalStorageContributors() {
        val contributorBytesCalls = AtomicInteger(0)
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "zero-io"),
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            initialGridKey = GridCacheKey.fromGrid(Grid.AGNI),
            eagerScan = false,
            externalStorageContributors = listOf(
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES,
                    purgePriority = 0,
                    bytesUsedProvider = {
                        contributorBytesCalls.incrementAndGet()
                        12L * AssetCacheManager.BYTES_PER_MIB
                    },
                ),
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS,
                    purgePriority = 1,
                    bytesUsedProvider = {
                        contributorBytesCalls.incrementAndGet()
                        30L * AssetCacheManager.BYTES_PER_MIB
                    },
                ),
            ),
        )

        val initial = manager.initialOverview()
        assertEquals(0, contributorBytesCalls.get())
        assertTrue(initial.externalContributorBytes.isEmpty())
        assertEquals(0L, initial.externalContributorsTotalBytes)
        assertEquals(0L, initial.sharedExternalBytesUsed)
        assertTrue(initial.sharedExternalContributorBytes.isEmpty())
        assertEquals(0L, initial.activeGridBytesUsed)
        assertEquals(0L, initial.totalBytesUsed)
    }

    @Test
    fun initialOverviewDoesNotInvokePerGridExternalStorageProvider() {
        val perGridCalls = AtomicInteger(0)
        val sharedCalls = AtomicInteger(0)
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "zero-io-per-grid"),
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            initialGridKey = GridCacheKey.fromGrid(Grid.AGNI),
            eagerScan = false,
            externalStorageContributors = listOf(
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES,
                    purgePriority = 0,
                    bytesUsedProvider = {
                        sharedCalls.incrementAndGet()
                        2L * AssetCacheManager.BYTES_PER_MIB
                    },
                    perGridBytesProvider = {
                        perGridCalls.incrementAndGet()
                        mapOf(
                            GridCacheKey.fromGrid(Grid.AGNI) to 8L * AssetCacheManager.BYTES_PER_MIB,
                            GridCacheKey.fromGrid(Grid.OSGRID) to 4L * AssetCacheManager.BYTES_PER_MIB,
                        )
                    },
                ),
            ),
        )

        val initial = manager.initialOverview()
        assertEquals(0, sharedCalls.get())
        assertEquals(0, perGridCalls.get())
        assertEquals(0L, initial.activeGridBytesUsed)
        assertEquals(0L, initial.sharedExternalBytesUsed)
        assertEquals(0L, initial.allGridsBytesUsed)
    }

    @Test
    fun overviewReportsWebViewAndTranslationContributorBytes() {
        val webViewBytes = AtomicLong(15L * AssetCacheManager.BYTES_PER_MIB)
        val mlKitBytes = AtomicLong(60L * AssetCacheManager.BYTES_PER_MIB)
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "overview-bytes"),
            initialTotalLimitBytes = 256L * AssetCacheManager.BYTES_PER_MIB,
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = GridCacheKey.fromGrid(Grid.AGNI),
            externalStorageContributors = listOf(
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES,
                    purgePriority = 0,
                    bytesUsedProvider = { webViewBytes.get() },
                ),
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS,
                    purgePriority = 1,
                    bytesUsedProvider = { mlKitBytes.get() },
                ),
            ),
        )
        manager.textures.putImmediate("tex-1", ByteArray(4096) { 1 })

        val ov = manager.overview()
        assertEquals(15L * AssetCacheManager.BYTES_PER_MIB, ov.externalContributorBytes[AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES])
        assertEquals(60L * AssetCacheManager.BYTES_PER_MIB, ov.externalContributorBytes[AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS])
        assertEquals(75L * AssetCacheManager.BYTES_PER_MIB, ov.externalContributorsTotalBytes)
        assertEquals(75L * AssetCacheManager.BYTES_PER_MIB, ov.sharedExternalBytesUsed)
        assertEquals(15L * AssetCacheManager.BYTES_PER_MIB, ov.sharedExternalContributorBytes[AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES])
        assertEquals(60L * AssetCacheManager.BYTES_PER_MIB, ov.sharedExternalContributorBytes[AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS])
        assertEquals(4096L, ov.activeGridBytesUsed)
        assertEquals(4096L, ov.totalBytesUsed)
        assertEquals(4096L, ov.allGridsBytesUsed)
        assertEquals(ov.allGridsBytesUsed, ov.gridEntries.sumOf { it.bytesUsed })
        assertEquals(4096L + 75L * AssetCacheManager.BYTES_PER_MIB, manager.allGridsTotalBytesUsed())
    }

    @Test
    fun overviewAttributesPerGridExternalBytesSeparatesSharedStorageAndIncludesWebViewOnlyInactiveGrids() {
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
        val aditiKey = GridCacheKey.fromGrid(Grid.ADITI)
        val perGridWebView = linkedMapOf(
            agniKey to 10L * AssetCacheManager.BYTES_PER_MIB,
            osgridKey to 5L * AssetCacheManager.BYTES_PER_MIB,
            aditiKey to 3L * AssetCacheManager.BYTES_PER_MIB,
        )
        val sharedWebViewOverhead = AtomicLong(2L * AssetCacheManager.BYTES_PER_MIB)
        val mlKitBytes = AtomicLong(60L * AssetCacheManager.BYTES_PER_MIB)

        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "per-grid-attribution"),
            initialTotalLimitBytes = 256L * AssetCacheManager.BYTES_PER_MIB,
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
            externalStorageContributors = listOf(
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES,
                    purgePriority = 0,
                    bytesUsedProvider = { sharedWebViewOverhead.get() },
                    perGridBytesProvider = { LinkedHashMap(perGridWebView) },
                ),
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS,
                    purgePriority = 1,
                    bytesUsedProvider = { mlKitBytes.get() },
                ),
            ),
        )
        manager.textures.putImmediate("tex-agni", ByteArray(4096) { 1 })
        // Create an inactive asset directory ONLY for aditi (osgrid is WebView-only with no asset dir).
        val aditiAssetDir = manager.gridDirectory(aditiKey).apply { mkdirs() }
        File(aditiAssetDir, "aditi-tex.dat").writeBytes(ByteArray(2048) { 2 })

        val ov = manager.overview()
        val expectedAgni = 4096L + 10L * AssetCacheManager.BYTES_PER_MIB
        val expectedOsgrid = 5L * AssetCacheManager.BYTES_PER_MIB
        val expectedAditi = 2048L + 3L * AssetCacheManager.BYTES_PER_MIB

        assertEquals(expectedAgni, ov.activeGridBytesUsed)
        assertEquals(expectedAgni, ov.totalBytesUsed)
        assertEquals(expectedAgni, ov.gridEntries.first { it.isActive }.bytesUsed)
        assertEquals(expectedOsgrid, ov.gridEntries.first { it.gridKey == osgridKey && !it.isActive }.bytesUsed)
        assertEquals(expectedAditi, ov.gridEntries.first { it.gridKey == aditiKey && !it.isActive }.bytesUsed)
        assertEquals(expectedAgni + expectedOsgrid + expectedAditi, ov.allGridsBytesUsed)
        assertEquals(ov.allGridsBytesUsed, ov.gridEntries.sumOf { it.bytesUsed })
        assertEquals(62L * AssetCacheManager.BYTES_PER_MIB, ov.sharedExternalBytesUsed)
        assertEquals(2L * AssetCacheManager.BYTES_PER_MIB, ov.sharedExternalContributorBytes[AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES])
        assertEquals(60L * AssetCacheManager.BYTES_PER_MIB, ov.sharedExternalContributorBytes[AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS])
        assertEquals(20L * AssetCacheManager.BYTES_PER_MIB, ov.externalContributorBytes[AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES])
        assertEquals(80L * AssetCacheManager.BYTES_PER_MIB, ov.externalContributorsTotalBytes)
        assertEquals(ov.allGridsBytesUsed + ov.sharedExternalBytesUsed, manager.allGridsTotalBytesUsed())

        // Clearing active grid drops active-grid usage to 0 while keeping other grids and shared storage intact.
        manager.clearAll()
        val _ = perGridWebView.remove(agniKey)
        val afterActiveClear = manager.overview()
        assertEquals(0L, afterActiveClear.activeGridBytesUsed)
        assertEquals(0L, afterActiveClear.gridEntries.first { it.isActive }.bytesUsed)
        assertEquals(expectedOsgrid + expectedAditi, afterActiveClear.allGridsBytesUsed)
        assertEquals(afterActiveClear.allGridsBytesUsed, afterActiveClear.gridEntries.sumOf { it.bytesUsed })
        assertEquals(62L * AssetCacheManager.BYTES_PER_MIB, afterActiveClear.sharedExternalBytesUsed)

        // Removing the WebView-only inactive grid removes its row from gridEntries.
        val _ = perGridWebView.remove(osgridKey)
        val afterOsgridClear = manager.overview()
        assertTrue(afterOsgridClear.gridEntries.none { it.gridKey == osgridKey })
        assertEquals(expectedAditi, afterOsgridClear.allGridsBytesUsed)
        assertEquals(afterOsgridClear.allGridsBytesUsed, afterOsgridClear.gridEntries.sumOf { it.bytesUsed })
    }

    @Test
    fun autoPurgeUnderLowDiskReclaimsContributorsInPriorityOrderAndReducesOverviewBytes() {
        val webViewBytes = AtomicLong(40L * AssetCacheManager.BYTES_PER_MIB)
        val mlKitBytes = AtomicLong(60L * AssetCacheManager.BYTES_PER_MIB)
        val simulatedFreeDisk = AtomicLong(100L * AssetCacheManager.BYTES_PER_MIB)
        val reclaimOrder = mutableListOf<String>()

        lateinit var manager: AssetCacheManager
        manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "low-disk-purge"),
            initialTotalLimitBytes = 512L * AssetCacheManager.BYTES_PER_MIB,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 200L * AssetCacheManager.BYTES_PER_MIB,
                autoPurgeEnabled = true,
                maxAssetAgeMs = 0L,
            ),
            freeSpaceProvider = { simulatedFreeDisk.get() },
            initialGridKey = GridCacheKey.fromGrid(Grid.AGNI),
            externalStorageContributors = listOf(
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS,
                    purgePriority = 1,
                    bytesUsedProvider = { mlKitBytes.get() },
                    reclaimer = { bytesToFree ->
                        // Verify AssetCacheManager.lock is NOT held while reclaimer runs.
                        assertEquals(GridCacheKey.fromGrid(Grid.AGNI), manager.activeGridKey())
                        reclaimOrder += AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS
                        val freed = minOf(mlKitBytes.get(), bytesToFree)
                        mlKitBytes.addAndGet(-freed)
                        simulatedFreeDisk.addAndGet(freed)
                        PurgeResult(filesRemoved = if (freed > 0L) 1 else 0, bytesFreed = freed)
                    },
                ),
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES,
                    purgePriority = 0,
                    bytesUsedProvider = { webViewBytes.get() },
                    reclaimer = { bytesToFree ->
                        assertEquals(GridCacheKey.fromGrid(Grid.AGNI), manager.activeGridKey())
                        reclaimOrder += AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES
                        val freed = minOf(webViewBytes.get(), bytesToFree)
                        webViewBytes.addAndGet(-freed)
                        simulatedFreeDisk.addAndGet(freed)
                        PurgeResult(filesRemoved = if (freed > 0L) 1 else 0, bytesFreed = freed)
                    },
                ),
            ),
        )

        val before = manager.overview()
        assertEquals(100L * AssetCacheManager.BYTES_PER_MIB, before.externalContributorsTotalBytes)
        assertTrue(before.diskPressureActive)

        val summary = manager.autoPurgeIfNeeded(nowMs = 1_000_000L)
        assertEquals(PurgeReason.LOW_DISK_SPACE, summary.reason)
        assertEquals(
            listOf(
                AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES,
                AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS,
            ),
            reclaimOrder,
        )
        assertEquals(2, summary.filesRemoved)
        assertEquals(100L * AssetCacheManager.BYTES_PER_MIB, summary.bytesFreed)

        val after = manager.overview()
        assertEquals(0L, after.externalContributorsTotalBytes)
        assertEquals(0L, after.totalBytesUsed)
    }

    @Test
    fun autoPurgeUnderHighWaterReclaimsContributors() {
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
        val perGridWebViewBytes = AtomicLong(30L * AssetCacheManager.BYTES_PER_MIB)
        val sharedWebViewBytes = AtomicLong(10L * AssetCacheManager.BYTES_PER_MIB)
        val mlKitBytes = AtomicLong(60L * AssetCacheManager.BYTES_PER_MIB)
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "high-water-purge"),
            initialTotalLimitBytes = 100L * AssetCacheManager.BYTES_PER_MIB,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 0L,
                highWaterRatio = 0.90f,
                lowWaterRatio = 0.75f,
                autoPurgeEnabled = true,
                maxAssetAgeMs = 0L,
            ),
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = GridCacheKey.fromGrid(Grid.AGNI),
            externalStorageContributors = listOf(
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES,
                    purgePriority = 0,
                    bytesUsedProvider = { sharedWebViewBytes.get() },
                    perGridBytesProvider = {
                        val v = perGridWebViewBytes.get()
                        if (v > 0L) mapOf(osgridKey to v) else emptyMap()
                    },
                    reclaimer = { bytesToFree ->
                        val freedPerGrid = minOf(perGridWebViewBytes.get(), bytesToFree)
                        perGridWebViewBytes.addAndGet(-freedPerGrid)
                        val remaining = bytesToFree - freedPerGrid
                        val freedShared = minOf(sharedWebViewBytes.get(), remaining)
                        sharedWebViewBytes.addAndGet(-freedShared)
                        val freed = freedPerGrid + freedShared
                        PurgeResult(filesRemoved = if (freed > 0L) 1 else 0, bytesFreed = freed)
                    },
                ),
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS,
                    purgePriority = 1,
                    bytesUsedProvider = { mlKitBytes.get() },
                    reclaimer = { bytesToFree ->
                        val freed = minOf(mlKitBytes.get(), bytesToFree)
                        mlKitBytes.addAndGet(-freed)
                        PurgeResult(filesRemoved = if (freed > 0L) 1 else 0, bytesFreed = freed)
                    },
                ),
            ),
        )

        val summary = manager.autoPurgeIfNeeded(nowMs = 2_000_000L)
        assertEquals(PurgeReason.CACHE_HIGH_WATER, summary.reason)
        assertEquals(25L * AssetCacheManager.BYTES_PER_MIB, summary.bytesFreed)
        assertEquals(5L * AssetCacheManager.BYTES_PER_MIB, perGridWebViewBytes.get())
        assertEquals(10L * AssetCacheManager.BYTES_PER_MIB, sharedWebViewBytes.get())
        assertEquals(60L * AssetCacheManager.BYTES_PER_MIB, mlKitBytes.get())
        val after = manager.overview()
        assertEquals(5L * AssetCacheManager.BYTES_PER_MIB, after.allGridsBytesUsed)
        assertEquals(70L * AssetCacheManager.BYTES_PER_MIB, after.sharedExternalBytesUsed)
        assertEquals(75L * AssetCacheManager.BYTES_PER_MIB, manager.allGridsTotalBytesUsed())
    }

    @Test
    fun atomicSnapshotProviderReadsOncePerCallAndNeverDoubleCountsAcrossSwaps() {
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
        val constantTotal = 40L * AssetCacheManager.BYTES_PER_MIB
        val beforeSwap = ExternalStorageSnapshot(
            sharedBytes = 30L * AssetCacheManager.BYTES_PER_MIB,
            perGridBytes = mapOf(agniKey to 10L * AssetCacheManager.BYTES_PER_MIB),
        )
        val afterSwap = ExternalStorageSnapshot(
            sharedBytes = 10L * AssetCacheManager.BYTES_PER_MIB,
            perGridBytes = mapOf(
                agniKey to 10L * AssetCacheManager.BYTES_PER_MIB,
                osgridKey to 20L * AssetCacheManager.BYTES_PER_MIB,
            ),
        )
        val currentSnapshot = AtomicReference(beforeSwap)
        val snapshotReads = AtomicInteger(0)
        val legacyCalls = AtomicInteger(0)
        val reclaimCalls = AtomicInteger(0)

        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "atomic-snapshot"),
            initialTotalLimitBytes = 50L * AssetCacheManager.BYTES_PER_MIB,
            initialPolicy = DiskSpacePolicy(
                minFreeDiskBytes = 0L,
                highWaterRatio = 0.90f,
                lowWaterRatio = 0.75f,
                autoPurgeEnabled = true,
                maxAssetAgeMs = 0L,
            ),
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
            eagerScan = false,
            externalStorageContributors = listOf(
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES,
                    purgePriority = 0,
                    bytesUsedProvider = {
                        legacyCalls.incrementAndGet()
                        999L * AssetCacheManager.BYTES_PER_MIB
                    },
                    perGridBytesProvider = {
                        legacyCalls.incrementAndGet()
                        mapOf(osgridKey to 999L * AssetCacheManager.BYTES_PER_MIB)
                    },
                    snapshotProvider = {
                        // Flip snapshot on every read to verify each caller reads only once.
                        val readIndex = snapshotReads.incrementAndGet()
                        if (readIndex % 2 == 1) {
                            currentSnapshot.getAndSet(afterSwap)
                        } else {
                            currentSnapshot.getAndSet(beforeSwap)
                        }
                    },
                    reclaimer = {
                        reclaimCalls.incrementAndGet()
                        PurgeResult()
                    },
                ),
            ),
        )

        // initialOverview() must remain zero-I/O and never invoke snapshotProvider.
        val initial = manager.initialOverview()
        assertEquals(0, snapshotReads.get())
        assertEquals(0, legacyCalls.get())
        assertEquals(0L, initial.externalContributorsTotalBytes)
        assertEquals(0L, initial.sharedExternalBytesUsed)

        // First overview() reads beforeSwap in a single snapshot call.
        val firstOverview = manager.overview()
        assertEquals(1, snapshotReads.get())
        assertEquals(0, legacyCalls.get())
        assertEquals(30L * AssetCacheManager.BYTES_PER_MIB, firstOverview.sharedExternalBytesUsed)
        assertEquals(10L * AssetCacheManager.BYTES_PER_MIB, firstOverview.activeGridBytesUsed)
        assertEquals(constantTotal, firstOverview.externalContributorsTotalBytes)
        assertEquals(constantTotal, firstOverview.allGridsBytesUsed + firstOverview.sharedExternalBytesUsed)

        // Second overview() reads afterSwap in a single snapshot call without mixing buckets.
        val secondOverview = manager.overview()
        assertEquals(2, snapshotReads.get())
        assertEquals(0, legacyCalls.get())
        assertEquals(10L * AssetCacheManager.BYTES_PER_MIB, secondOverview.sharedExternalBytesUsed)
        assertEquals(10L * AssetCacheManager.BYTES_PER_MIB, secondOverview.activeGridBytesUsed)
        assertEquals(30L * AssetCacheManager.BYTES_PER_MIB, secondOverview.allGridsBytesUsed)
        assertEquals(constantTotal, secondOverview.externalContributorsTotalBytes)
        assertEquals(constantTotal, secondOverview.allGridsBytesUsed + secondOverview.sharedExternalBytesUsed)

        // allGridsTotalBytesUsed() reads once per call and never double-counts to 60 MiB.
        assertEquals(constantTotal, manager.allGridsTotalBytesUsed())
        assertEquals(3, snapshotReads.get())
        assertEquals(constantTotal, manager.allGridsTotalBytesUsed())
        assertEquals(4, snapshotReads.get())

        // High-water mark is 45 MiB (90% of 50 MiB); 40 MiB must not trigger spurious eviction.
        val purgeSummary = manager.autoPurgeIfNeeded(nowMs = 3_000_000L)
        assertEquals(PurgeReason.NONE, purgeSummary.reason)
        assertEquals(0, reclaimCalls.get())
        assertEquals(0, legacyCalls.get())
    }

    @Test
    fun failingAndNegativeAtomicSnapshotProvidersDegradeSafelyToZero() {
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "atomic-snapshot-guards"),
            initialTotalLimitBytes = 64L * AssetCacheManager.BYTES_PER_MIB,
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
            externalStorageContributors = listOf(
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES,
                    purgePriority = 0,
                    snapshotProvider = { error("boom") },
                ),
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS,
                    purgePriority = 1,
                    snapshotProvider = {
                        ExternalStorageSnapshot(
                            sharedBytes = -512L,
                            perGridBytes = mapOf(agniKey to -1024L),
                        )
                    },
                ),
            ),
        )

        val ov = manager.overview()
        assertEquals(0L, ov.externalContributorsTotalBytes)
        assertEquals(0L, ov.sharedExternalBytesUsed)
        assertEquals(0L, ov.activeGridBytesUsed)
        assertEquals(0L, manager.allGridsTotalBytesUsed())
    }

    @Test
    fun overviewSeparatesReclaimableAndPreservedBytesAcrossActiveInactiveAndSharedContributors() {
        val agniKey = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridKey = GridCacheKey.fromGrid(Grid.OSGRID)
        val kitelyKey = GridCacheKey.fromGrid(Grid.KITELY)
        val mib = AssetCacheManager.BYTES_PER_MIB

        val manager = AssetCacheManager(
            initialRootDir = File(tempRoot, "clear-lifecycle-separation"),
            initialTotalLimitBytes = 256L * mib,
            freeSpaceProvider = { 4L * AssetCacheManager.BYTES_PER_GIB },
            initialGridKey = agniKey,
            externalStorageContributors = listOf(
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_WEBVIEW_PROFILES,
                    purgePriority = 0,
                    snapshotProvider = {
                        ExternalStorageSnapshot(
                            sharedBytes = 2L * mib,
                            perGridBytes = mapOf(
                                agniKey to 3L * mib,
                                osgridKey to 4L * mib,
                            ),
                        )
                    },
                    clearLifecycle = ExternalStorageClearLifecycle.CLEARED_ON_GRID_CLEAR,
                ),
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_TRANSLATION_MODELS,
                    purgePriority = 1,
                    bytesUsedProvider = { 30L * mib },
                    clearLifecycle = ExternalStorageClearLifecycle.CLEARED_ON_ALL_GRIDS_CLEAR,
                ),
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_FILAMAT_CACHE,
                    purgePriority = 2,
                    bytesUsedProvider = { 6L * mib },
                    clearLifecycle = ExternalStorageClearLifecycle.PRESERVED_ON_MANUAL_CLEAR,
                ),
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_OUTFIT_LOOKBOOK,
                    purgePriority = 3,
                    perGridBytesProvider = {
                        mapOf(
                            agniKey to 1L * mib,
                            osgridKey to 2L * mib,
                        )
                    },
                    clearLifecycle = ExternalStorageClearLifecycle.CLEARED_ON_GRID_CLEAR,
                ),
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_BUG_REPORTS,
                    purgePriority = 4,
                    bytesUsedProvider = { 5L * mib },
                    clearLifecycle = ExternalStorageClearLifecycle.PRESERVED_ON_MANUAL_CLEAR,
                ),
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_CHAT_LOGS,
                    purgePriority = 5,
                    bytesUsedProvider = { 1L * mib },
                    perGridBytesProvider = {
                        mapOf(
                            agniKey to 7L * mib,
                            osgridKey to 8L * mib,
                            kitelyKey to 9L * mib,
                        )
                    },
                    clearLifecycle = ExternalStorageClearLifecycle.PRESERVED_ON_MANUAL_CLEAR,
                ),
                ExternalStorageContributor(
                    id = AssetCacheManager.CONTRIBUTOR_APPSEARCH_INDEX,
                    purgePriority = 6,
                    bytesUsedProvider = { 3L * mib },
                    clearLifecycle = ExternalStorageClearLifecycle.PRESERVED_ON_MANUAL_CLEAR,
                ),
            ),
        )
        manager.textures.putImmediate("agni-tex", ByteArray(4096) { 0x42 })

        val ov = manager.overview()

        // Active grid (agni): 4096 B bucket + 3 MiB webview + 1 MiB lookbook reclaimable; 7 MiB chat logs preserved.
        val expectedAgniReclaimable = 4096L + 3L * mib + 1L * mib
        val expectedAgniPreserved = 7L * mib
        assertEquals(expectedAgniReclaimable + expectedAgniPreserved, ov.activeGridBytesUsed)
        assertEquals(expectedAgniReclaimable, ov.activeGridReclaimableBytes)
        assertEquals(expectedAgniPreserved, ov.activeGridPreservedBytes)

        val agniEntry = ov.gridEntries.first { it.gridKey == agniKey }
        assertTrue(agniEntry.isActive)
        assertEquals(expectedAgniReclaimable + expectedAgniPreserved, agniEntry.bytesUsed)
        assertEquals(expectedAgniReclaimable, agniEntry.reclaimableBytes)
        assertEquals(expectedAgniPreserved, agniEntry.preservedBytes)

        // Inactive grid (osgrid): 4 MiB webview + 2 MiB lookbook reclaimable; 8 MiB chat logs preserved.
        val osgridEntry = ov.gridEntries.first { it.gridKey == osgridKey }
        assertEquals(14L * mib, osgridEntry.bytesUsed)
        assertEquals(6L * mib, osgridEntry.reclaimableBytes)
        assertEquals(8L * mib, osgridEntry.preservedBytes)

        // Chat-log-only inactive grid (kitely): 0 B reclaimable; 9 MiB preserved.
        val kitelyEntry = ov.gridEntries.first { it.gridKey == kitelyKey }
        assertEquals(9L * mib, kitelyEntry.bytesUsed)
        assertEquals(0L, kitelyEntry.reclaimableBytes)
        assertEquals(9L * mib, kitelyEntry.preservedBytes)

        // Shared storage: webview (2 MiB) + translation (30 MiB) reclaimable; filamat (6) + bug reports (5) + legacy chat (1) + appsearch (3) = 15 MiB preserved.
        assertEquals(47L * mib, ov.sharedExternalBytesUsed)
        assertEquals(32L * mib, ov.sharedReclaimableExternalBytes)
        assertEquals(15L * mib, ov.sharedPreservedExternalBytes)
        assertEquals(7, ov.sharedExternalContributorBytes.size)
        assertEquals(ov.sharedExternalBytesUsed, ov.sharedExternalContributorBytes.values.sum())

        // All grids + clear-all reclaimable excludes all preserved per-grid and shared bytes.
        val expectedAllGridsReclaimable = expectedAgniReclaimable + 6L * mib
        val expectedAllGridsPreserved = (7L + 8L + 9L) * mib
        assertEquals(expectedAllGridsReclaimable, ov.allGridsReclaimableBytes)
        assertEquals(expectedAllGridsPreserved, ov.allGridsPreservedBytes)
        assertEquals(expectedAllGridsReclaimable + expectedAllGridsPreserved, ov.allGridsBytesUsed)
        assertEquals(expectedAllGridsReclaimable + 32L * mib, ov.clearAllReclaimableBytes)
    }
}
