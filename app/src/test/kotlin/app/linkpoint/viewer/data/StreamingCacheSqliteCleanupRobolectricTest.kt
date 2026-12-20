package app.linkpoint.viewer.data

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.InetSocketAddress
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
@OptIn(UnstableApi::class)
class StreamingCacheSqliteCleanupRobolectricTest {

    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("linkpoint-simplecache-sqlite-robo").toFile()
    }

    @After
    fun tearDown() {
        val _ = tempRoot.deleteRecursively()
    }

    @Test
    fun clearStreamingCacheDropsSqliteTablesDeletesFilesAndAllowsReopen() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val cacheRoot = File(tempRoot, "grid-clear").apply { val _ = mkdirs() }
        val streamingDir = File(cacheRoot, "streaming")
        val payload1 = ByteArray(16 * 1024) { index -> (index % 251).toByte() }
        val payload2 = ByteArray(12 * 1024) { index -> ((index + 17) % 251).toByte() }

        val server = startLoopbackServer(
            mapOf(
                "/track1.mp3" to payload1,
                "/track2.mp3" to payload2,
            ),
        )
        val httpClient = OkHttpClient()
        val controller = newController(context, cacheRoot)
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"

            // 1. Open real SimpleCache via buildMediaDataSourceFactory and cache a finite payload.
            val read1 = fetchThroughStreamingCache(controller, httpClient, "$baseUrl/track1.mp3")
            assertArrayEquals(payload1, read1)

            val uid1 = singleUidHex(streamingDir)
            assertTrue("Expected .exo chunk files in $streamingDir", hasFilesWithExtension(streamingDir, ".exo"))
            assertTrue(
                "Expected streamingBytesUsed() >= payload1 size",
                controller.streamingBytesUsed() >= payload1.size.toLong(),
            )

            val tablesBeforeClear = queryExoPlayerCacheTables(context)
            assertTrue(
                "Expected ExoPlayerCacheIndex table for uid $uid1 in $tablesBeforeClear",
                tablesBeforeClear.contains("ExoPlayerCacheIndex$uid1"),
            )
            assertTrue(
                "Expected ExoPlayerCacheFileMetadata table for uid $uid1 in $tablesBeforeClear",
                tablesBeforeClear.contains("ExoPlayerCacheFileMetadata$uid1"),
            )

            // 2. clearStreamingCache() drops SQLite tables, deletes files, and resets bytes used.
            controller.clearStreamingCache()

            val tablesAfterClear = queryExoPlayerCacheTables(context)
            assertFalse(
                "Expected ExoPlayerCacheIndex$uid1 to be dropped, found $tablesAfterClear",
                tablesAfterClear.contains("ExoPlayerCacheIndex$uid1"),
            )
            assertFalse(
                "Expected ExoPlayerCacheFileMetadata$uid1 to be dropped, found $tablesAfterClear",
                tablesAfterClear.contains("ExoPlayerCacheFileMetadata$uid1"),
            )
            assertFalse("Expected .uid files deleted after clear", hasFilesWithExtension(streamingDir, ".uid"))
            assertFalse("Expected .exo files deleted after clear", hasFilesWithExtension(streamingDir, ".exo"))
            assertEquals(0L, controller.streamingBytesUsed())

            // 3. Reopening via buildMediaDataSourceFactory creates a fresh SimpleCache and writes cleanly.
            val read2 = fetchThroughStreamingCache(controller, httpClient, "$baseUrl/track2.mp3")
            assertArrayEquals(payload2, read2)

            val uid2 = singleUidHex(streamingDir)
            assertTrue("Expected new .exo chunk files after reopen", hasFilesWithExtension(streamingDir, ".exo"))
            assertTrue(
                "Expected streamingBytesUsed() >= payload2 size after reopen",
                controller.streamingBytesUsed() >= payload2.size.toLong(),
            )

            val tablesAfterReopen = queryExoPlayerCacheTables(context)
            assertTrue(
                "Expected fresh ExoPlayerCacheIndex$uid2 in $tablesAfterReopen",
                tablesAfterReopen.contains("ExoPlayerCacheIndex$uid2"),
            )
            assertTrue(
                "Expected fresh ExoPlayerCacheFileMetadata$uid2 in $tablesAfterReopen",
                tablesAfterReopen.contains("ExoPlayerCacheFileMetadata$uid2"),
            )
        } finally {
            controller.release()
            server.stop(0)
            httpClient.dispatcher.executorService.shutdown()
            httpClient.connectionPool.evictAll()
        }
    }

    @Test
    fun deleteStreamingDirectoryOnInactiveGridDropsOnlyInactiveSqliteTablesAndPreservesActiveCache() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val gridARoot = File(tempRoot, "grid-a").apply { val _ = mkdirs() }
        val gridBRoot = File(tempRoot, "grid-b").apply { val _ = mkdirs() }
        val gridAStreamingDir = File(gridARoot, "streaming")
        val gridBStreamingDir = File(gridBRoot, "streaming")
        val payloadA = ByteArray(10 * 1024) { index -> (index % 199).toByte() }
        val payloadB = ByteArray(14 * 1024) { index -> ((index + 31) % 199).toByte() }
        val payloadB2 = ByteArray(8 * 1024) { index -> ((index + 73) % 199).toByte() }

        val server = startLoopbackServer(
            mapOf(
                "/grid-a.mp3" to payloadA,
                "/grid-b.mp3" to payloadB,
                "/grid-b-2.mp3" to payloadB2,
            ),
        )
        val httpClient = OkHttpClient()
        val controller = newController(context, gridARoot)
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"

            // 1. Populate grid-a streaming cache.
            assertArrayEquals(payloadA, fetchThroughStreamingCache(controller, httpClient, "$baseUrl/grid-a.mp3"))
            val uidA = singleUidHex(gridAStreamingDir)

            // 2. Reconfigure to grid-b and populate grid-b streaming cache.
            controller.reconfigure(
                newRootDir = gridBRoot,
                newStreamingLimitBytes = 16L * 1024L * 1024L,
                newDownloadsLimitBytes = 12L * 1024L * 1024L,
                newStreamingEnabled = true,
                newDownloadsEnabled = false,
            )
            assertArrayEquals(payloadB, fetchThroughStreamingCache(controller, httpClient, "$baseUrl/grid-b.mp3"))
            val uidB = singleUidHex(gridBStreamingDir)
            assertNotEquals("Expected distinct SimpleCache UIDs per grid directory", uidA, uidB)

            val tablesBeforeDelete = queryExoPlayerCacheTables(context)
            assertTrue(tablesBeforeDelete.contains("ExoPlayerCacheIndex$uidA"))
            assertTrue(tablesBeforeDelete.contains("ExoPlayerCacheFileMetadata$uidA"))
            assertTrue(tablesBeforeDelete.contains("ExoPlayerCacheIndex$uidB"))
            assertTrue(tablesBeforeDelete.contains("ExoPlayerCacheFileMetadata$uidB"))

            // 3. Delete inactive grid-a streaming directory.
            controller.deleteStreamingDirectory(gridAStreamingDir)

            val tablesAfterDelete = queryExoPlayerCacheTables(context)
            assertFalse(
                "Expected inactive ExoPlayerCacheIndex$uidA to be dropped, found $tablesAfterDelete",
                tablesAfterDelete.contains("ExoPlayerCacheIndex$uidA"),
            )
            assertFalse(
                "Expected inactive ExoPlayerCacheFileMetadata$uidA to be dropped, found $tablesAfterDelete",
                tablesAfterDelete.contains("ExoPlayerCacheFileMetadata$uidA"),
            )
            assertFalse("Expected grid-a .uid files deleted", hasFilesWithExtension(gridAStreamingDir, ".uid"))
            assertFalse("Expected grid-a .exo files deleted", hasFilesWithExtension(gridAStreamingDir, ".exo"))

            // 4. Active grid-b SQLite tables and cached bytes remain intact and usable.
            assertTrue(
                "Expected active ExoPlayerCacheIndex$uidB to remain in $tablesAfterDelete",
                tablesAfterDelete.contains("ExoPlayerCacheIndex$uidB"),
            )
            assertTrue(
                "Expected active ExoPlayerCacheFileMetadata$uidB to remain in $tablesAfterDelete",
                tablesAfterDelete.contains("ExoPlayerCacheFileMetadata$uidB"),
            )
            assertTrue(controller.streamingBytesUsed() >= payloadB.size.toLong())
            assertArrayEquals(payloadB2, fetchThroughStreamingCache(controller, httpClient, "$baseUrl/grid-b-2.mp3"))
            assertTrue(controller.streamingBytesUsed() >= (payloadB.size + payloadB2.size).toLong())
        } finally {
            controller.release()
            server.stop(0)
            httpClient.dispatcher.executorService.shutdown()
            httpClient.connectionPool.evictAll()
        }
    }

    @Test
    fun deleteStreamingDirectoryOnActiveDirectoryReleasesCacheDropsSqliteTablesAndAllowsReopen() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val activeRoot = File(tempRoot, "grid-active").apply { val _ = mkdirs() }
        val activeStreamingDir = File(activeRoot, "streaming")
        val payload1 = ByteArray(12 * 1024) { index -> (index % 173).toByte() }
        val payload2 = ByteArray(9 * 1024) { index -> ((index + 41) % 173).toByte() }

        val server = startLoopbackServer(
            mapOf(
                "/active-1.mp3" to payload1,
                "/active-2.mp3" to payload2,
            ),
        )
        val httpClient = OkHttpClient()
        val controller = newController(context, activeRoot)
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"

            // 1. Open active SimpleCache and write payload1.
            assertArrayEquals(payload1, fetchThroughStreamingCache(controller, httpClient, "$baseUrl/active-1.mp3"))
            val uid1 = singleUidHex(activeStreamingDir)
            val tablesBefore = queryExoPlayerCacheTables(context)
            assertTrue(tablesBefore.contains("ExoPlayerCacheIndex$uid1"))
            assertTrue(tablesBefore.contains("ExoPlayerCacheFileMetadata$uid1"))

            // 2. deleteStreamingDirectory() on the currently open directory releases SimpleCache and drops tables.
            controller.deleteStreamingDirectory(activeStreamingDir)

            val tablesAfterDelete = queryExoPlayerCacheTables(context)
            assertFalse(
                "Expected active ExoPlayerCacheIndex$uid1 to be dropped, found $tablesAfterDelete",
                tablesAfterDelete.contains("ExoPlayerCacheIndex$uid1"),
            )
            assertFalse(
                "Expected active ExoPlayerCacheFileMetadata$uid1 to be dropped, found $tablesAfterDelete",
                tablesAfterDelete.contains("ExoPlayerCacheFileMetadata$uid1"),
            )
            assertFalse("Expected active .uid files deleted", hasFilesWithExtension(activeStreamingDir, ".uid"))
            assertFalse("Expected active .exo files deleted", hasFilesWithExtension(activeStreamingDir, ".exo"))
            assertEquals(0L, controller.streamingBytesUsed())

            // 3. Reopen the same streaming directory cleanly and write payload2.
            assertArrayEquals(payload2, fetchThroughStreamingCache(controller, httpClient, "$baseUrl/active-2.mp3"))
            val uid2 = singleUidHex(activeStreamingDir)
            val tablesAfterReopen = queryExoPlayerCacheTables(context)
            assertTrue(tablesAfterReopen.contains("ExoPlayerCacheIndex$uid2"))
            assertTrue(tablesAfterReopen.contains("ExoPlayerCacheFileMetadata$uid2"))
            assertTrue(controller.streamingBytesUsed() >= payload2.size.toLong())

            // 4. Deleting a non-existent or already-empty directory succeeds without throwing or affecting active tables.
            val missingDir = File(tempRoot, "does-not-exist/streaming")
            val emptyDir = File(tempRoot, "empty-grid/streaming").apply { val _ = mkdirs() }
            controller.deleteStreamingDirectory(missingDir)
            controller.deleteStreamingDirectory(emptyDir)

            val tablesAfterEdgeCases = queryExoPlayerCacheTables(context)
            assertTrue(tablesAfterEdgeCases.contains("ExoPlayerCacheIndex$uid2"))
            assertTrue(tablesAfterEdgeCases.contains("ExoPlayerCacheFileMetadata$uid2"))
        } finally {
            controller.release()
            server.stop(0)
            httpClient.dispatcher.executorService.shutdown()
            httpClient.connectionPool.evictAll()
        }
    }

    @Test
    fun simpleCacheDeleteFailureLogsWarningAndFallsBackToFileDeletion() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val cacheRoot = File(tempRoot, "delete-failure-log").apply { val _ = mkdirs() }
        val activeStreamingDir = File(cacheRoot, "streaming").apply { val _ = mkdirs() }
        val activeFile = File(activeStreamingDir, "active.exo").apply { writeBytes(ByteArray(128) { 0x11 }) }
        val inactiveStreamingDir = File(tempRoot, "inactive-failure-log/streaming").apply { val _ = mkdirs() }
        val inactiveFile = File(inactiveStreamingDir, "inactive.exo").apply { writeBytes(ByteArray(128) { 0x22 }) }

        val controller = newController(context, cacheRoot)
        try {
            controller.simpleCacheDeleteAction = { dir ->
                throw IllegalStateException("Simulated SQLite lock failure for ${dir.name}")
            }

            ShadowLog.clear()
            controller.clearStreamingCache()
            assertFalse("Fallback must still delete active file", activeFile.exists())
            val clearWarnings = ShadowLog.getLogsForTag("StreamingCacheCtrl")
                .filter { it.type == Log.WARN && it.msg.contains("SimpleCache.delete failed") }
            assertEquals("Expected one Log.w for clearStreamingCache failure", 1, clearWarnings.size)

            ShadowLog.clear()
            controller.deleteStreamingDirectory(inactiveStreamingDir)
            assertFalse("Fallback must still delete inactive file", inactiveFile.exists())
            val deleteWarnings = ShadowLog.getLogsForTag("StreamingCacheCtrl")
                .filter { it.type == Log.WARN && it.msg.contains("SimpleCache.delete failed") }
            assertEquals("Expected one Log.w for deleteStreamingDirectory failure", 1, deleteWarnings.size)
        } finally {
            controller.release()
        }
    }

    private fun newController(context: Context, rootDir: File): StreamingCacheController = StreamingCacheController(
        context = context,
        initialRootDir = rootDir,
        initialStreamingLimitBytes = 16L * 1024L * 1024L,
        initialDownloadsLimitBytes = 12L * 1024L * 1024L,
        initialStreamingEnabled = true,
        initialDownloadsEnabled = false,
    )

    private fun fetchThroughStreamingCache(
        controller: StreamingCacheController,
        httpClient: OkHttpClient,
        url: String,
    ): ByteArray {
        val cacheFactory = controller.buildMediaDataSourceFactory("LinkpointTest") as CacheDataSource.Factory
        // Override only the upstream factory on this returned CacheDataSource.Factory so the
        // loopback test server is reachable without relaxing production ParcelMediaHttpGuard.
        val dataSource = cacheFactory
            .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(httpClient))
            .createDataSource()
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        try {
            val _ = dataSource.open(DataSpec(Uri.parse(url)))
            while (true) {
                val read = dataSource.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT) break
                if (read > 0) {
                    output.write(buffer, 0, read)
                }
            }
        } finally {
            dataSource.close()
        }
        return output.toByteArray()
    }

    private fun startLoopbackServer(routes: Map<String, ByteArray>): HttpServer {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        routes.forEach { (path, payload) ->
            server.createContext(path) { exchange ->
                exchange.responseHeaders.add("Content-Type", "audio/mpeg")
                exchange.sendResponseHeaders(200, payload.size.toLong())
                exchange.responseBody.use { body ->
                    body.write(payload)
                }
            }
        }
        server.start()
        return server
    }

    private fun queryExoPlayerCacheTables(context: Context): Set<String> {
        val dbProvider = StandaloneDatabaseProvider(context)
        try {
            val tables = LinkedHashSet<String>()
            dbProvider.readableDatabase.rawQuery(
                "SELECT name FROM sqlite_master WHERE type = 'table' " +
                    "AND (name LIKE 'ExoPlayerCacheIndex%' OR name LIKE 'ExoPlayerCacheFileMetadata%')",
                null,
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val _ = tables.add(cursor.getString(0))
                }
            }
            return tables
        } finally {
            dbProvider.close()
        }
    }

    private fun singleUidHex(streamingDir: File): String {
        val uidFiles = streamingDir.listFiles { file ->
            file.isFile && file.name.endsWith(".uid")
        }.orEmpty()
        assertEquals("Expected exactly one .uid file in $streamingDir", 1, uidFiles.size)
        return uidFiles.single().name.removeSuffix(".uid")
    }

    private fun hasFilesWithExtension(dir: File, suffix: String): Boolean {
        if (!dir.exists()) return false
        return dir.walkTopDown().any { it.isFile && it.name.endsWith(suffix) }
    }
}
