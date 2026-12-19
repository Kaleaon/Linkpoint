package app.linkpoint.core.image

import app.linkpoint.core.awaitIdle
import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class TextureFetcherRuntimeLimitsTest {

    private fun solidJ2k(size: Int, r: Byte = 0x30, g: Byte = 0x60, b: Byte = 0x90.toByte()): ByteArray {
        val rgb = ByteArray(size * size * 3)
        for (i in 0 until size * size) {
            rgb[i * 3] = r
            rgb[i * 3 + 1] = g
            rgb[i * 3 + 2] = b
        }
        return J2kEncoder.encodeCodestream(rgb, size, size, components = 3)
    }

    @Test
    fun updateTierLimitsToConstrainedClampsCapsEvictsOversizedEntriesAndPreservesDiskCache() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val cacheDir = File(System.getProperty("java.io.tmpdir"), "tex-tier-limits-${UUID.randomUUID()}")
        try {
            val j2k512 = solidJ2k(512)
            val j2k128 = solidJ2k(128)
            val idLarge = UUID.randomUUID()
            val idSmall = UUID.randomUUID()
            val httpCalls = AtomicInteger(0)
            val http = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    httpCalls.incrementAndGet()
                    val body = if (url.contains(idLarge.toString())) j2k512 else j2k128
                    return HttpResponse(200, body)
                }

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val diskCache = DiskByteCache(cacheDir, initialMaxBytes = 8L * 1024 * 1024)
            val fetcher = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.STANDARD,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                maxDimension = 1024,
                diskCache = diskCache,
                generateCpuMipChain = false,
            )

            assertEquals(TextureFetcher.MAX_SUPPORTED_DIMENSION, fetcher.tierMaxDimension)
            assertEquals(1024, fetcher.maxDimension)

            // Decode one 512px texture at 1024 cap and one 128px texture at 128 cap while STANDARD.
            val _ = fetcher.request(idLarge)
            val _ = fetcher.requestForDistance(idSmall, targetMaxDimension = 128)
            scope.awaitIdle(timeoutMs = 5_000L, what = "standard decodes")
            assertEquals(512, fetcher.peek(idLarge)!!.width)
            assertEquals(128, fetcher.peek(idSmall)!!.width)
            assertEquals(2, httpCalls.get())

            // Re-applying STANDARD is a no-op and preserves existing decoded entries.
            fetcher.updateTierLimits(TextureMemoryTier.STANDARD)
            assertEquals(1024, fetcher.maxDimension)
            assertNotNull(fetcher.peek(idLarge))

            // Runtime reclassification to CONSTRAINED lowers ceilings and evicts oversized entries.
            fetcher.updateTierLimits(TextureMemoryTier.CONSTRAINED)
            assertEquals(256, fetcher.tierMaxDimension)
            assertEquals(256, fetcher.maxDimension)
            assertEquals(TextureMemoryTier.CONSTRAINED.maxResponseBytes, fetcher.maxResponseBytes)
            assertEquals(TextureMemoryTier.CONSTRAINED.maxSourcePixels, fetcher.maxSourcePixels)
            assertNull("Oversized 512px entry must be evicted on CONSTRAINED downgrade", fetcher.peek(idLarge))
            assertNotNull("128px entry fits within 256px ceiling and stays cached", fetcher.peek(idSmall))

            // On-disk raw J2K cache was NOT cleared: re-requesting decodes at 256px with zero extra HTTP calls.
            assertTrue(diskCache.contains("tex_$idLarge"))
            val _ = fetcher.request(idLarge)
            scope.awaitIdle(timeoutMs = 5_000L, what = "constrained re-decode from disk")
            val redecoded = fetcher.peek(idLarge)!!
            assertTrue("Expected re-decoded width <= 256, got ${redecoded.width}", redecoded.width <= 256)
            assertTrue("Expected re-decoded height <= 256, got ${redecoded.height}", redecoded.height <= 256)
            assertEquals("Re-decoding after downgrade must reuse disk cache without extra HTTP fetch", 2, httpCalls.get())
        } finally {
            scope.cancel()
            cacheDir.deleteRecursively()
        }
    }

    @Test
    fun updateCacheLimitsShrinksCapsAndImmediatelyTrimsExcessLruEntries() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val j2k128 = solidJ2k(128)
            val http = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(200, j2k128)

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val fetcher = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.STANDARD,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                maxDimension = 256,
                generateCpuMipChain = false,
            )

            // Populate 3 full decoded textures (each 128x128 RGBA = 65,536 bytes).
            val fullIds = List(3) { UUID.randomUUID() }
            for (id in fullIds) {
                val _ = fetcher.request(id)
                scope.awaitIdle(timeoutMs = 5_000L, what = "full decode $id")
            }
            val singleEntryBytes = TextureEviction.gpuBytes(fetcher.peek(fullIds.last())!!)
            assertTrue(singleEntryBytes > 0L)

            // Shrink decoded cache cap to fit at most 1 full entry + smaller staged raw cap.
            val newStagedCap = 2L * 1024 * 1024
            fetcher.updateCacheLimits(
                maxDecodedCacheBytes = singleEntryBytes,
                maxStagedRawBytes = newStagedCap,
            )

            assertEquals(singleEntryBytes, fetcher.maxDecodedCacheBytes)
            assertEquals(newStagedCap, fetcher.maxStagedRawBytesLimit)
            assertEquals(
                "Expected excess full LRU entries to be trimmed immediately",
                1,
                fullIds.count { fetcher.peek(it) != null },
            )
            assertNotNull("Most-recently-used full entry should survive trim", fetcher.peek(fullIds.last()))

            // Populate 3 mip preview entries and shrink mip cache cap to fit at most 1 mip entry.
            val mipIds = List(3) { UUID.randomUUID() }
            for (id in mipIds) {
                val _ = fetcher.requestMip(id, targetMaxDimension = 64)
                scope.awaitIdle(timeoutMs = 5_000L, what = "mip decode $id")
            }
            val singleMipBytes = TextureEviction.gpuBytes(fetcher.peekMip(mipIds.last())!!)
            assertTrue(singleMipBytes > 0L)

            fetcher.updateCacheLimits(
                maxMipCacheBytes = singleMipBytes,
            )

            assertEquals(singleMipBytes, fetcher.maxMipCacheBytes)
            assertEquals(
                "Expected excess mip LRU entries to be trimmed immediately",
                1,
                mipIds.count { fetcher.peekMip(it) != null },
            )
            assertNotNull("Most-recently-used mip entry should survive trim", fetcher.peekMip(mipIds.last()))
        } finally {
            scope.cancel()
        }
    }
}
