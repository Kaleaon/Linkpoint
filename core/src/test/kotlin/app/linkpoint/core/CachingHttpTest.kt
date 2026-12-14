package app.linkpoint.core

import app.linkpoint.core.cache.CachingHttp
import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.HttpResponseTooLargeException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class CachingHttpTest {

    @Test
    fun getRunsDiskCacheReadsAndWritesExclusivelyOnIoDispatcher() = runBlocking {
        val tempDir = Files.createTempDirectory("caching-http-io-test").toFile()
        val callerDispatcher = Executors.newSingleThreadExecutor { r ->
            Thread(r, "caching-http-caller").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val ioDispatcher = Executors.newSingleThreadExecutor { r ->
            Thread(r, "caching-http-io").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        try {
            val diskReadThreads = CopyOnWriteArrayList<String>()
            val diskWriteThreads = CopyOnWriteArrayList<String>()
            val disk = DiskByteCache(tempDir, 1024L * 1024L)
            disk.pendingReader = {
                diskReadThreads += Thread.currentThread().name
                null
            }
            disk.backgroundWriter = { _, _, _ ->
                diskWriteThreads += Thread.currentThread().name
                false
            }

            val delegateCalls = AtomicInteger(0)
            val delegate = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    delegateCalls.incrementAndGet()
                    return HttpResponse(200, "tile-bytes".toByteArray(Charsets.UTF_8))
                }

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(200, ByteArray(0))
            }

            val cachingHttp = CachingHttp(
                delegate = delegate,
                diskCache = disk,
                ioDispatcher = ioDispatcher,
            )

            val url = "https://map.secondlife.com/map-1-1000-1000-objects.jpg"
            val first = withContext(callerDispatcher) { cachingHttp.get(url) }
            assertEquals(200, first.status)
            assertArrayEquals("tile-bytes".toByteArray(Charsets.UTF_8), first.body)
            assertEquals(1, delegateCalls.get())
            assertEquals(1, diskReadThreads.size)
            assertTrue("diskCache.get must run on ioDispatcher: $diskReadThreads", diskReadThreads.all { it.startsWith("caching-http-io") })
            assertEquals(1, diskWriteThreads.size)
            assertTrue("diskCache.put must run on ioDispatcher: $diskWriteThreads", diskWriteThreads.all { it.startsWith("caching-http-io") })

            diskReadThreads.clear()
            diskWriteThreads.clear()

            val second = withContext(callerDispatcher) { cachingHttp.get(url) }
            assertEquals(200, second.status)
            assertArrayEquals(first.body, second.body)
            assertEquals("cached GET must not invoke delegate", 1, delegateCalls.get())
            assertEquals(1, diskReadThreads.size)
            assertTrue("cached diskCache.get must run on ioDispatcher: $diskReadThreads", diskReadThreads.all { it.startsWith("caching-http-io") })
            assertTrue("cache hit must not write to disk", diskWriteThreads.isEmpty())
        } finally {
            callerDispatcher.close()
            ioDispatcher.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun getPreservesMaxResponseBytesCheckAndCacheabilityRules() = runBlocking {
        val tempDir = Files.createTempDirectory("caching-http-rules-test").toFile()
        val callerDispatcher = Executors.newSingleThreadExecutor { r ->
            Thread(r, "caching-http-rules-caller").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val ioDispatcher = Executors.newSingleThreadExecutor { r ->
            Thread(r, "caching-http-rules-io").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        try {
            val diskReadThreads = CopyOnWriteArrayList<String>()
            val diskWriteThreads = CopyOnWriteArrayList<String>()
            val disk = DiskByteCache(tempDir, 1024L * 1024L)
            disk.pendingReader = {
                diskReadThreads += Thread.currentThread().name
                null
            }
            disk.backgroundWriter = { _, _, _ ->
                diskWriteThreads += Thread.currentThread().name
                false
            }

            val delegateCalls = AtomicInteger(0)
            val delegate = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    delegateCalls.incrementAndGet()
                    return HttpResponse(200, ByteArray(1024) { 0x5A })
                }

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(200, ByteArray(0))
            }

            val cachingHttp = CachingHttp(
                delegate = delegate,
                diskCache = disk,
                ioDispatcher = ioDispatcher,
            )

            // Populate cacheable URL, then verify HttpResponseTooLargeException on tight maxResponseBytes.
            val cacheableUrl = "https://example.com/assets/tile.png"
            val populated = withContext(callerDispatcher) {
                cachingHttp.get(cacheableUrl, maxResponseBytes = 2048)
            }
            assertEquals(1024, populated.body.size)
            assertEquals(1, delegateCalls.get())

            diskReadThreads.clear()
            try {
                withContext(callerDispatcher) {
                    cachingHttp.get(cacheableUrl, maxResponseBytes = 512)
                }
                fail("Expected HttpResponseTooLargeException when cached body exceeds maxResponseBytes")
            } catch (_: HttpResponseTooLargeException) {
                // Expected.
            }
            assertEquals(1, diskReadThreads.size)
            assertTrue("oversized cache check must read on ioDispatcher: $diskReadThreads", diskReadThreads.all { it.startsWith("caching-http-rules-io") })

            // Non-cacheable requests must bypass diskCache completely.
            diskReadThreads.clear()
            diskWriteThreads.clear()
            val noStore = withContext(callerDispatcher) {
                cachingHttp.get(cacheableUrl, headers = mapOf("Cache-Control" to "no-store"))
            }
            assertEquals(200, noStore.status)
            val extEnv = withContext(callerDispatcher) {
                cachingHttp.get("https://sim.example/cap/ExtEnvironment")
            }
            assertEquals(200, extEnv.status)
            val eventQueue = withContext(callerDispatcher) {
                cachingHttp.get("https://sim.example/cap/EventQueueGet")
            }
            assertEquals(200, eventQueue.status)
            assertEquals(4, delegateCalls.get())
            assertTrue("non-cacheable GET must not read diskCache", diskReadThreads.isEmpty())
            assertTrue("non-cacheable GET must not write diskCache", diskWriteThreads.isEmpty())
        } finally {
            callerDispatcher.close()
            ioDispatcher.close()
            tempDir.deleteRecursively()
        }
    }
}
