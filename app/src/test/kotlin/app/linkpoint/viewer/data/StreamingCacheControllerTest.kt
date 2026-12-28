package app.linkpoint.viewer.data

import android.content.Context
import android.content.ContextWrapper
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.CacheBucket
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.annotation.DelicateCoilApi
import com.sun.net.httpserver.HttpServer
import okhttp3.Cache
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class StreamingCacheControllerTest {

    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("linkpoint-streaming-cache-test").toFile()
    }

    @OptIn(DelicateCoilApi::class)
    @After
    fun tearDown() {
        SingletonImageLoader.reset()
        val _ = tempRoot.deleteRecursively()
    }

    private fun testCacheContext(cacheDir: File): Context = object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getCacheDir(): File = cacheDir
    }

    @Test
    fun downloadsExtraBytesUsedSkipsDirectoryWalksWhenOkHttpAndCoilCachesAreActive() {
        val cacheRoot = File(tempRoot, "downloads-active").apply { mkdirs() }
        val httpDir = File(cacheRoot, "downloads_http").apply { mkdirs() }
        val coilDir = File(cacheRoot, "downloads_coil").apply { mkdirs() }
        File(httpDir, "stale-http.bin").writeBytes(ByteArray(2048) { 1 })
        File(coilDir, "stale-coil.bin").writeBytes(ByteArray(3072) { 2 })

        val controller = StreamingCacheController(
            context = ContextWrapper(null),
            initialRootDir = cacheRoot,
            initialStreamingLimitBytes = 16L * 1024L * 1024L,
            initialDownloadsLimitBytes = 12L * 1024L * 1024L,
            initialStreamingEnabled = true,
            initialDownloadsEnabled = true,
        )
        try {
            val walkedDirs = CopyOnWriteArrayList<String>()
            val defaultScanner = controller.directorySizeScanner
            controller.directorySizeScanner = { dir ->
                walkedDirs.add(dir.name)
                defaultScanner(dir)
            }

            // OkHttp Cache and Coil DiskCache are both active and return valid sizes without walking disk.
            repeat(4) {
                val bytes = controller.downloadsExtraBytesUsed()
                assertTrue("Reported bytes should be non-negative", bytes >= 0L)
            }
            assertTrue(
                "downloadsExtraBytesUsed() must not walk downloads_http or downloads_coil when caches are active, " +
                    "but walked: $walkedDirs",
                walkedDirs.isEmpty(),
            )

            // Disabling downloads nulls out OkHttp & Coil caches so fallback walks disk.
            controller.reconfigure(
                newRootDir = cacheRoot,
                newStreamingLimitBytes = 16L * 1024L * 1024L,
                newDownloadsLimitBytes = 12L * 1024L * 1024L,
                newStreamingEnabled = true,
                newDownloadsEnabled = false,
            )
            val fallbackBytes = controller.downloadsExtraBytesUsed()
            assertTrue(fallbackBytes >= 2048L + 3072L)
            assertEquals(listOf("downloads_http", "downloads_coil"), walkedDirs)
        } finally {
            controller.release()
        }
    }

    @Test
    fun streamingBytesUsedCachesFallbackSizeWhileSimpleCacheIsNullAndInvalidatesOnReset() {
        val cacheRoot = File(tempRoot, "streaming-fallback").apply { mkdirs() }
        val streamingDir = File(cacheRoot, "streaming").apply { mkdirs() }
        File(streamingDir, "chunk1.bin").writeBytes(ByteArray(4096) { 0x11 })

        val controller = StreamingCacheController(
            context = ContextWrapper(null),
            initialRootDir = cacheRoot,
            initialStreamingLimitBytes = 16L * 1024L * 1024L,
            initialDownloadsLimitBytes = 12L * 1024L * 1024L,
            initialStreamingEnabled = true,
            initialDownloadsEnabled = true,
        )
        try {
            val walkCount = AtomicInteger(0)
            val defaultScanner = controller.directorySizeScanner
            controller.directorySizeScanner = { dir ->
                if (dir.name == "streaming") {
                    walkCount.incrementAndGet()
                }
                defaultScanner(dir)
            }

            // Repeated calls while simpleCache is null reuse the cached fallback size.
            repeat(5) {
                assertEquals(4096L, controller.streamingBytesUsed())
            }
            assertEquals("streaming directory should be walked once while cached", 1, walkCount.get())

            // Adding another file without invalidation still serves the cached fallback size.
            File(streamingDir, "chunk2.bin").writeBytes(ByteArray(2048) { 0x22 })
            assertEquals(4096L, controller.streamingBytesUsed())
            assertEquals(1, walkCount.get())

            // reconfigure() invalidates the cached fallback size so the next call rescans once.
            controller.reconfigure(
                newRootDir = cacheRoot,
                newStreamingLimitBytes = 32L * 1024L * 1024L,
                newDownloadsLimitBytes = 12L * 1024L * 1024L,
                newStreamingEnabled = true,
                newDownloadsEnabled = true,
            )
            assertEquals(6144L, controller.streamingBytesUsed())
            assertEquals(6144L, controller.streamingBytesUsed())
            assertEquals("reconfigure() should cause exactly one rescan", 2, walkCount.get())

            // clearStreamingCache() invalidates the cached fallback size and clears the directory.
            controller.clearStreamingCache()
            assertEquals(0L, controller.streamingBytesUsed())
            assertEquals(0L, controller.streamingBytesUsed())
            assertEquals("clearStreamingCache() should cause exactly one rescan", 3, walkCount.get())
        } finally {
            controller.release()
        }
    }

    @Test
    fun willResetStreamingCacheMatchesReconfigureAcrossRootLimitEnabledAndNoOpChanges() {
        val rootA = File(tempRoot, "will-reset-a").apply { mkdirs() }
        val rootB = File(tempRoot, "will-reset-b").apply { mkdirs() }
        val controller = StreamingCacheController(
            context = ContextWrapper(null),
            initialRootDir = rootA,
            initialStreamingLimitBytes = 16L * 1024L * 1024L,
            initialDownloadsLimitBytes = 12L * 1024L * 1024L,
            initialStreamingEnabled = true,
            initialDownloadsEnabled = true,
        )
        try {
            val releaseCallbacks = AtomicInteger(0)
            controller.onBeforeSimpleCacheReleaseForTesting = {
                val _ = releaseCallbacks.incrementAndGet()
            }

            // Identical streaming settings must not trigger a reset.
            assertFalse(
                controller.willResetStreamingCache(
                    newRootDir = rootA,
                    newStreamingLimitBytes = 16L * 1024L * 1024L,
                    newStreamingEnabled = true,
                ),
            )
            controller.reconfigure(
                newRootDir = rootA,
                newStreamingLimitBytes = 16L * 1024L * 1024L,
                newDownloadsLimitBytes = 24L * 1024L * 1024L, // downloads-only change
                newStreamingEnabled = true,
                newDownloadsEnabled = false,
            )
            assertEquals("Downloads-only reconfigure must not release SimpleCache", 0, releaseCallbacks.get())

            // Limit change must predict and trigger reset.
            assertTrue(
                controller.willResetStreamingCache(
                    newRootDir = rootA,
                    newStreamingLimitBytes = 32L * 1024L * 1024L,
                    newStreamingEnabled = true,
                ),
            )
            controller.reconfigure(
                newRootDir = rootA,
                newStreamingLimitBytes = 32L * 1024L * 1024L,
                newDownloadsLimitBytes = 24L * 1024L * 1024L,
                newStreamingEnabled = true,
                newDownloadsEnabled = false,
            )
            assertEquals(1, releaseCallbacks.get())

            // Enabled flag change must predict and trigger reset.
            assertTrue(
                controller.willResetStreamingCache(
                    newRootDir = rootA,
                    newStreamingLimitBytes = 32L * 1024L * 1024L,
                    newStreamingEnabled = false,
                ),
            )
            controller.reconfigure(
                newRootDir = rootA,
                newStreamingLimitBytes = 32L * 1024L * 1024L,
                newDownloadsLimitBytes = 24L * 1024L * 1024L,
                newStreamingEnabled = false,
                newDownloadsEnabled = false,
            )
            assertEquals(2, releaseCallbacks.get())

            // Root directory change must predict and trigger reset.
            assertTrue(
                controller.willResetStreamingCache(
                    newRootDir = rootB,
                    newStreamingLimitBytes = 32L * 1024L * 1024L,
                    newStreamingEnabled = false,
                ),
            )
            controller.reconfigure(
                newRootDir = rootB,
                newStreamingLimitBytes = 32L * 1024L * 1024L,
                newDownloadsLimitBytes = 24L * 1024L * 1024L,
                newStreamingEnabled = false,
                newDownloadsEnabled = false,
            )
            assertEquals(3, releaseCallbacks.get())
        } finally {
            controller.release()
        }
    }

    @Test
    fun combinedDownloadsCapsDoNotExceedDownloadsBucketLimit() {
        val cacheRoot = File(tempRoot, "downloads-budget").apply { mkdirs() }
        val manager = AssetCacheManager(
            initialRootDir = cacheRoot,
            initialTotalLimitBytes = 2048L * AssetCacheManager.BYTES_PER_MIB, // 2 GiB default
        )
        val downloadsBudget = manager.bucketLimitBytes(CacheBucket.DOWNLOADS)
        val controller = StreamingCacheController(
            context = ContextWrapper(null),
            initialRootDir = manager.rootDirectory(),
            initialStreamingLimitBytes = manager.bucketLimitBytes(CacheBucket.STREAMING),
            initialDownloadsLimitBytes = downloadsBudget,
            initialStreamingEnabled = true,
            initialDownloadsEnabled = true,
        )
        try {
            val diskCap = manager.downloads.maxBytes()
            val httpCap = controller.httpCacheLimitBytes()
            val coilCap = controller.coilCacheLimitBytes()
            assertTrue("Disk downloads cap must be positive", diskCap > 0L)
            assertTrue("HTTP downloads cap must be positive", httpCap > 0L)
            assertTrue("Coil downloads cap must be positive", coilCap > 0L)
            assertTrue(
                "Combined DOWNLOADS caps ($diskCap + $httpCap + $coilCap) must not exceed $downloadsBudget",
                diskCap + httpCap + coilCap <= downloadsBudget,
            )
            assertEquals(downloadsBudget, diskCap + httpCap + coilCap)
        } finally {
            controller.release()
        }
    }

    @Test
    fun reclaimDownloadsExtraBytesAndReclaimStreamingBytesRespectActiveMediaSession() {
        val cacheRoot = File(tempRoot, "reclaim-media").apply { mkdirs() }
        val httpDir = File(cacheRoot, "downloads_http").apply { mkdirs() }
        val coilDir = File(cacheRoot, "downloads_coil").apply { mkdirs() }
        val streamingDir = File(cacheRoot, "streaming").apply { mkdirs() }

        val oldHttp = File(httpDir, "old.bin").apply {
            writeBytes(ByteArray(4096) { 1 })
            val _ = setLastModified(1_000L)
        }
        val oldCoil = File(coilDir, "old.bin").apply {
            writeBytes(ByteArray(4096) { 2 })
            val _ = setLastModified(2_000L)
        }
        val oldStream = File(streamingDir, "old_seg.bin").apply {
            writeBytes(ByteArray(4096) { 3 })
            val _ = setLastModified(1_000L)
        }
        val newStream = File(streamingDir, "new_seg.bin").apply {
            writeBytes(ByteArray(4096) { 4 })
            val _ = setLastModified(5_000L)
        }

        val mediaActive = AtomicBoolean(true)
        val controller = StreamingCacheController(
            context = ContextWrapper(null),
            initialRootDir = cacheRoot,
            initialStreamingLimitBytes = 16L * 1024L * 1024L,
            initialDownloadsLimitBytes = 12L * 1024L * 1024L,
            initialStreamingEnabled = true,
            initialDownloadsEnabled = false, // Exercise directory fallback for downloads_http & downloads_coil
            isMediaSessionActive = { mediaActive.get() },
        )
        try {
            // 1. Reclaim downloads_http and downloads_coil files.
            val dlResult = controller.reclaimDownloadsExtraBytes(6000L)
            assertEquals(2, dlResult.filesRemoved)
            assertEquals(8192L, dlResult.bytesFreed)
            assertFalse(oldHttp.exists())
            assertFalse(oldCoil.exists())

            // 2. While a media session is active and SimpleCache is inactive, streaming/ reclamation defers safely.
            val deferred = controller.reclaimStreamingBytes(4096L)
            assertEquals(0, deferred.filesRemoved)
            assertEquals(0L, deferred.bytesFreed)
            assertTrue(oldStream.exists())
            assertTrue(newStream.exists())

            // 3. Once media playback stops, oldest streaming/ files are reclaimed and fallback cache is invalidated.
            mediaActive.set(false)
            assertEquals(8192L, controller.streamingBytesUsed())
            val reclaimed = controller.reclaimStreamingBytes(4096L)
            assertEquals(1, reclaimed.filesRemoved)
            assertEquals(4096L, reclaimed.bytesFreed)
            assertFalse("Oldest streaming file should be deleted first", oldStream.exists())
            assertTrue("Newer streaming file should survive", newStream.exists())
            assertEquals(4096L, controller.streamingBytesUsed())
        } finally {
            controller.release()
        }
    }

    @OptIn(DelicateCoilApi::class)
    @Test
    fun coilImageLoaderDisablesDiskCacheWhenDownloadsDisabledOrBelowThreshold() {
        SingletonImageLoader.reset()
        val appCacheDir = File(tempRoot, "app-cache-disk-policy").apply { mkdirs() }
        val cacheRoot = File(tempRoot, "grid-disk-policy").apply { mkdirs() }
        val ctx = testCacheContext(appCacheDir)

        val controller = StreamingCacheController(
            context = ctx,
            initialRootDir = cacheRoot,
            initialStreamingLimitBytes = 16L * 1024L * 1024L,
            initialDownloadsLimitBytes = 12L * 1024L * 1024L,
            initialStreamingEnabled = true,
            initialDownloadsEnabled = false,
        )
        try {
            controller.installCoilImageLoader()

            // 1. Downloads disabled -> diskCache must be null (no fallback to cacheDir/image_cache).
            val disabledLoader = SingletonImageLoader.get(ctx)
            assertNull("Coil diskCache must be null when downloads are disabled", disabledLoader.diskCache)
            assertFalse(File(appCacheDir, "image_cache").exists())

            // 2. Downloads enabled but budget < 3 MiB (share < 1 MiB) -> diskCache must remain null.
            controller.reconfigure(
                newRootDir = cacheRoot,
                newStreamingLimitBytes = 16L * 1024L * 1024L,
                newDownloadsLimitBytes = 2L * 1024L * 1024L,
                newStreamingEnabled = true,
                newDownloadsEnabled = true,
            )
            val belowThresholdLoader = SingletonImageLoader.get(ctx)
            assertNotSame(disabledLoader, belowThresholdLoader)
            assertNull(
                "Coil diskCache must be null when downloadsLimitBytes is below 3 MiB",
                belowThresholdLoader.diskCache,
            )
            assertFalse(File(appCacheDir, "image_cache").exists())

            // 3. Downloads enabled with budget >= 3 MiB -> diskCache points to <rootDir>/downloads_coil.
            controller.reconfigure(
                newRootDir = cacheRoot,
                newStreamingLimitBytes = 16L * 1024L * 1024L,
                newDownloadsLimitBytes = 12L * 1024L * 1024L,
                newStreamingEnabled = true,
                newDownloadsEnabled = true,
            )
            val enabledLoader = SingletonImageLoader.get(ctx)
            val enabledDiskCache = enabledLoader.diskCache
            assertNotNull("Coil diskCache must be enabled when budget >= 3 MiB", enabledDiskCache)
            assertEquals(
                File(cacheRoot, "downloads_coil").canonicalFile,
                enabledDiskCache!!.directory.toFile().canonicalFile,
            )
            assertFalse(File(appCacheDir, "image_cache").exists())
        } finally {
            controller.release()
        }
    }

    @OptIn(DelicateCoilApi::class)
    @Test
    fun coilImageLoaderShutsDownPreviousLoaderAfterSwapOnReconfigureAndOnRelease() {
        SingletonImageLoader.reset()
        val appCacheDir = File(tempRoot, "app-cache-shutdown").apply { mkdirs() }
        val gridA = File(tempRoot, "grid-a").apply { mkdirs() }
        val gridB = File(tempRoot, "grid-b").apply { mkdirs() }
        val ctx = testCacheContext(appCacheDir)

        val controller = StreamingCacheController(
            context = ctx,
            initialRootDir = gridA,
            initialStreamingLimitBytes = 16L * 1024L * 1024L,
            initialDownloadsLimitBytes = 12L * 1024L * 1024L,
            initialStreamingEnabled = true,
            initialDownloadsEnabled = true,
        )
        val shutdownEvents = CopyOnWriteArrayList<Pair<ImageLoader, ImageLoader>>()
        val defaultShutdown = controller.coilImageLoaderShutdownAction
        controller.coilImageLoaderShutdownAction = { loader ->
            shutdownEvents.add(loader to SingletonImageLoader.get(ctx))
            defaultShutdown(loader)
        }

        controller.installCoilImageLoader()
        val firstLoader = SingletonImageLoader.get(ctx)
        assertEquals(
            File(gridA, "downloads_coil").canonicalFile,
            firstLoader.diskCache!!.directory.toFile().canonicalFile,
        )

        // Reconfigure to another grid -> installs next loader first, then shuts down previous loader.
        controller.reconfigure(
            newRootDir = gridB,
            newStreamingLimitBytes = 16L * 1024L * 1024L,
            newDownloadsLimitBytes = 12L * 1024L * 1024L,
            newStreamingEnabled = true,
            newDownloadsEnabled = true,
        )
        val secondLoader = SingletonImageLoader.get(ctx)
        assertNotSame(firstLoader, secondLoader)
        assertEquals(
            File(gridB, "downloads_coil").canonicalFile,
            secondLoader.diskCache!!.directory.toFile().canonicalFile,
        )
        assertEquals("Previous loader should be shut down on reconfigure", 1, shutdownEvents.size)
        assertSame(firstLoader, shutdownEvents[0].first)
        assertSame(
            "SingletonImageLoader must already point to nextLoader before previousLoader shuts down",
            secondLoader,
            shutdownEvents[0].second,
        )

        // Release -> shuts down the active tracked loader.
        controller.release()
        assertEquals("Active loader should be shut down on release", 2, shutdownEvents.size)
        assertSame(secondLoader, shutdownEvents[1].first)
    }

    @OptIn(DelicateCoilApi::class)
    @Test
    fun legacyGlobalCoilImageCacheIsPurgedOnInstallAndClearDownloadsExtraCache() {
        SingletonImageLoader.reset()
        val appCacheDir = File(tempRoot, "app-cache-legacy").apply { mkdirs() }
        val cacheRoot = File(tempRoot, "grid-legacy").apply { mkdirs() }
        val legacyDir = File(appCacheDir, "image_cache").apply { mkdirs() }
        val leakedTileOnInstall = File(legacyDir, "leaked-tile-1.bin").apply {
            writeBytes(ByteArray(1024) { 7 })
        }
        assertTrue(leakedTileOnInstall.exists())

        val ctx = testCacheContext(appCacheDir)
        val controller = StreamingCacheController(
            context = ctx,
            initialRootDir = cacheRoot,
            initialStreamingLimitBytes = 16L * 1024L * 1024L,
            initialDownloadsLimitBytes = 12L * 1024L * 1024L,
            initialStreamingEnabled = true,
            initialDownloadsEnabled = true,
        )
        try {
            controller.installCoilImageLoader()
            assertFalse(
                "installCoilImageLoader() should purge pre-existing cacheDir/image_cache",
                legacyDir.exists(),
            )

            // Recreate stale legacy image_cache and verify clearDownloadsExtraCache() purges it.
            val _ = legacyDir.mkdirs()
            val leakedTileOnClear = File(legacyDir, "leaked-tile-2.bin").apply {
                writeBytes(ByteArray(2048) { 9 })
            }
            assertTrue(leakedTileOnClear.exists())

            controller.clearDownloadsExtraCache()
            assertFalse(
                "clearDownloadsExtraCache() should purge cacheDir/image_cache",
                legacyDir.exists(),
            )
        } finally {
            controller.release()
        }
    }

    @Test
    fun okHttpCacheInterceptorsReportBytesWrittenAndSkipDiskWritesUnderDiskPressure() {
        val cacheRoot = File(tempRoot, "okhttp-write-gate").apply { mkdirs() }
        val httpCacheDir = File(tempRoot, "okhttp-local-cache").apply { mkdirs() }
        val pressureActive = AtomicBoolean(false)
        val reportedBytes = AtomicLong(0L)
        val controller = StreamingCacheController(
            context = ContextWrapper(null),
            initialRootDir = cacheRoot,
            initialStreamingLimitBytes = 16L * 1024L * 1024L,
            initialDownloadsLimitBytes = 12L * 1024L * 1024L,
            initialStreamingEnabled = true,
            initialDownloadsEnabled = false,
            isDiskPressureActive = { pressureActive.get() },
            onExternalBytesWritten = { bytes -> reportedBytes.addAndGet(bytes) },
        )

        val payload1 = ByteArray(2048) { 0x41 }
        val payload2 = ByteArray(3072) { 0x42 }
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/tile1") { ex ->
            ex.responseHeaders.add("Cache-Control", "public, max-age=3600")
            ex.sendResponseHeaders(200, payload1.size.toLong())
            ex.responseBody.use { it.write(payload1) }
        }
        server.createContext("/tile2") { ex ->
            ex.responseHeaders.add("Cache-Control", "public, max-age=3600")
            ex.sendResponseHeaders(200, payload2.size.toLong())
            ex.responseBody.use { it.write(payload2) }
        }
        server.start()

        val httpCache = Cache(httpCacheDir, 4L * 1024L * 1024L)
        val client = controller.attachOkHttpCacheInterceptors(
            OkHttpClient.Builder().cache(httpCache),
            httpCache,
        ).build()

        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"

            // 1. Healthy disk: cacheable response is written to OkHttp cache and reported via callback.
            client.newCall(Request.Builder().url("$baseUrl/tile1").build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals(payload1.size, resp.body.bytes().size)
            }
            assertEquals("Expected OkHttp cache write to be committed", 1, httpCache.writeSuccessCount())
            assertEquals("Expected reported bytes to match written payload", payload1.size.toLong(), reportedBytes.get())

            // 2. Disk pressure active: new cacheable response bypasses disk cache writes, while existing
            //    cached entry (/tile1) remains readable from cache.
            pressureActive.set(true)
            client.newCall(Request.Builder().url("$baseUrl/tile2").build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals(payload2.size, resp.body.bytes().size)
            }
            assertEquals("OkHttp must not write new entries during disk pressure", 1, httpCache.writeSuccessCount())
            assertEquals("onExternalBytesWritten must not advance during disk pressure", payload1.size.toLong(), reportedBytes.get())

            // Existing cached /tile1 still serves from cache with zero network/write activity.
            client.newCall(Request.Builder().url("$baseUrl/tile1").build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertNotNull("Cached response should remain readable during disk pressure", resp.cacheResponse)
                assertNull("Cached hit should not hit network", resp.networkResponse)
                assertEquals(payload1.size, resp.body.bytes().size)
            }
            assertEquals(1, httpCache.writeSuccessCount())
            assertEquals(payload1.size.toLong(), reportedBytes.get())
        } finally {
            httpCache.close()
            server.stop(0)
            controller.release()
        }
    }

    @Test
    fun clearStreamingCacheAndDeleteStreamingDirectoryInvokeSimpleCacheDeleteBeforeFallback() {
        val activeRoot = File(tempRoot, "streaming-delete-active").apply { mkdirs() }
        val activeStreamingDir = File(activeRoot, "streaming").apply { mkdirs() }
        val activeUid = File(activeStreamingDir, "0001.uid").apply { writeBytes(ByteArray(16) { 0x10 }) }
        val activeChunk = File(activeStreamingDir, "chunk.exo").apply { writeBytes(ByteArray(2048) { 0x11 }) }

        val inactiveStreamingDir = File(tempRoot, "streaming-delete-inactive/streaming").apply { mkdirs() }
        val inactiveUid = File(inactiveStreamingDir, "0002.uid").apply { writeBytes(ByteArray(16) { 0x20 }) }
        val inactiveChunk = File(inactiveStreamingDir, "chunk.exo").apply { writeBytes(ByteArray(1024) { 0x22 }) }

        val controller = StreamingCacheController(
            context = ContextWrapper(null),
            initialRootDir = activeRoot,
            initialStreamingLimitBytes = 16L * 1024L * 1024L,
            initialDownloadsLimitBytes = 12L * 1024L * 1024L,
            initialStreamingEnabled = true,
            initialDownloadsEnabled = false,
        )
        try {
            val recorded = CopyOnWriteArrayList<Pair<File, Boolean>>()
            var throwOnDelete = false
            controller.simpleCacheDeleteAction = { dir ->
                val uidExists = dir.listFiles()?.any { it.name.endsWith(".uid") } == true
                val _ = recorded.add(dir.canonicalFile to uidExists)
                if (throwOnDelete) {
                    throw IllegalStateException("Simulated SQLite deletion failure")
                }
            }

            // 1. clearStreamingCache() invokes SimpleCache.delete while UID file still exists and falls back to file deletion.
            assertTrue(controller.streamingBytesUsed() >= 2048L)
            controller.clearStreamingCache()
            assertEquals(1, recorded.size)
            assertEquals(activeStreamingDir.canonicalFile, recorded[0].first)
            assertTrue("SimpleCache.delete must run before UID file is removed", recorded[0].second)
            assertFalse("Fallback must delete active UID file", activeUid.exists())
            assertFalse("Fallback must delete active chunk file", activeChunk.exists())
            assertEquals(0L, controller.streamingBytesUsed())

            // 2. deleteStreamingDirectory() invokes SimpleCache.delete and falls back cleanly even when SimpleCache.delete throws.
            throwOnDelete = true
            controller.deleteStreamingDirectory(inactiveStreamingDir)
            assertEquals(2, recorded.size)
            assertEquals(inactiveStreamingDir.canonicalFile, recorded[1].first)
            assertTrue("SimpleCache.delete must run before inactive UID file is removed", recorded[1].second)
            assertFalse("Fallback must delete inactive UID file after exception", inactiveUid.exists())
            assertFalse("Fallback must delete inactive chunk file after exception", inactiveChunk.exists())

            // 3. deleteStreamingDirectory() on active streaming dir invalidates cached fallback bytes.
            File(activeStreamingDir, "0003.uid").writeBytes(ByteArray(16) { 0x30 })
            File(activeStreamingDir, "chunk2.exo").writeBytes(ByteArray(4096) { 0x33 })
            controller.reconfigure(
                newRootDir = activeRoot,
                newStreamingLimitBytes = 32L * 1024L * 1024L,
                newDownloadsLimitBytes = 12L * 1024L * 1024L,
                newStreamingEnabled = true,
                newDownloadsEnabled = false,
            )
            assertEquals(4112L, controller.streamingBytesUsed())
            controller.deleteStreamingDirectory(activeStreamingDir)
            assertEquals(3, recorded.size)
            assertEquals(activeStreamingDir.canonicalFile, recorded[2].first)
            assertTrue(recorded[2].second)
            assertEquals(0L, controller.streamingBytesUsed())
        } finally {
            controller.release()
        }
    }

    @OptIn(DelicateCoilApi::class)
    @Test
    fun reconfigureToNewRootOpensFreshCachesStrictlyUnderNewRoot() {
        SingletonImageLoader.reset()
        val appCacheDir = File(tempRoot, "app-cache-relocate").apply { mkdirs() }
        val oldRoot = File(tempRoot, "old-grid-root").apply { mkdirs() }
        val newRoot = File(tempRoot, "new-grid-root").apply { mkdirs() }
        val ctx = testCacheContext(appCacheDir)

        val controller = StreamingCacheController(
            context = ctx,
            initialRootDir = oldRoot,
            initialStreamingLimitBytes = 16L * 1024L * 1024L,
            initialDownloadsLimitBytes = 12L * 1024L * 1024L,
            initialStreamingEnabled = true,
            initialDownloadsEnabled = true,
        )
        try {
            controller.installCoilImageLoader()
            val oldLoader = SingletonImageLoader.get(ctx)
            assertEquals(
                File(oldRoot, "downloads_coil").canonicalFile,
                oldLoader.diskCache!!.directory.toFile().canonicalFile,
            )

            // Remove old extra dirs before reconfiguring so we verify reconfigure never recreates them in oldRoot.
            val oldHttpDir = File(oldRoot, "downloads_http")
            val oldCoilDir = File(oldRoot, "downloads_coil")
            val _ = oldHttpDir.deleteRecursively()
            val _ = oldCoilDir.deleteRecursively()

            controller.reconfigure(
                newRootDir = newRoot,
                newStreamingLimitBytes = 16L * 1024L * 1024L,
                newDownloadsLimitBytes = 12L * 1024L * 1024L,
                newStreamingEnabled = true,
                newDownloadsEnabled = true,
            )

            assertEquals(newRoot.canonicalFile, controller.currentRootDir().canonicalFile)
            assertFalse("reconfigure must not recreate downloads_http in oldRoot", oldHttpDir.exists())
            assertFalse("reconfigure must not recreate downloads_coil in oldRoot", oldCoilDir.exists())
            assertTrue("reconfigure must create downloads_http in newRoot", File(newRoot, "downloads_http").isDirectory)
            assertTrue("reconfigure must create downloads_coil in newRoot", File(newRoot, "downloads_coil").isDirectory)

            val newLoader = SingletonImageLoader.get(ctx)
            assertNotSame(oldLoader, newLoader)
            assertEquals(
                File(newRoot, "downloads_coil").canonicalFile,
                newLoader.diskCache!!.directory.toFile().canonicalFile,
            )
            assertTrue("oldRoot should delete cleanly after reconfigure", oldRoot.deleteRecursively())
        } finally {
            controller.release()
        }
    }
}
