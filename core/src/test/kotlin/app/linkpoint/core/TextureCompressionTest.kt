package app.linkpoint.core

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.image.CompressedTextureCacheCodec
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.image.TextureBlockCompressor
import app.linkpoint.core.image.TextureCompressionProfile
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class TextureCompressionTest {
    private val fakeCompressor = TextureBlockCompressor { _, width, height, format ->
        if (!format.isCompressed) return@TextureBlockCompressor null
        val out = ArrayList<ByteArray>()
        var w = width.coerceAtLeast(1)
        var h = height.coerceAtLeast(1)
        var level = 0
        while (true) {
            val size = format.mipLevelBytes(w, h).toInt()
            val bytes = ByteArray(size) { ((it + level + format.wireId.toInt()) and 0xFF).toByte() }
            out += bytes
            if (w <= 1 && h <= 1) break
            w = (w / 2).coerceAtLeast(1)
            h = (h / 2).coerceAtLeast(1)
            level++
        }
        out
    }

    @Test
    fun codecRoundTripPreservesMetadataAndMipBytes() {
        val levels = fakeCompressor.compressMipChain(ByteArray(16 * 16 * 4), 16, 16, TexturePixelFormat.ASTC_4X4)!!
        val original = TextureData(
            width = 16,
            height = 16,
            hasAlpha = true,
            levels = levels,
            isFullyTransparent = false,
            isPreviewMip = true,
            targetMaxDimension = 64,
            pixelFormat = TexturePixelFormat.ASTC_4X4,
        )
        val encoded = CompressedTextureCacheCodec.encode(original)
        assertNotNull(encoded)

        val decoded = CompressedTextureCacheCodec.decode(encoded!!, targetMaxDimension = 64)
        assertNotNull(decoded)
        assertEquals(16, decoded!!.width)
        assertEquals(16, decoded.height)
        assertEquals(true, decoded.hasAlpha)
        assertEquals(false, decoded.isFullyTransparent)
        assertEquals(true, decoded.isPreviewMip)
        assertEquals(TexturePixelFormat.ASTC_4X4, decoded.pixelFormat)
        assertEquals(levels.size, decoded.levels.size)
        for (i in levels.indices) {
            assertArrayEquals(levels[i], decoded.levels[i])
        }
    }

    @Test
    fun codecInvalidatesWrongVersionOrCorruptedPayload() {
        assertEquals(2.toShort(), CompressedTextureCacheCodec.FORMAT_VERSION)
        assertEquals("v2", CompressedTextureCacheCodec.CACHE_VERSION_TAG)

        val levels = fakeCompressor.compressMipChain(ByteArray(8 * 8 * 4), 8, 8, TexturePixelFormat.ETC2_RGB8)!!
        val original = TextureData(8, 8, false, levels, pixelFormat = TexturePixelFormat.ETC2_RGB8)
        val encoded = CompressedTextureCacheCodec.encode(original)!!

        // Version-1 blobs must be rejected after bumping to version 2.
        val version1 = encoded.copyOf()
        version1[4] = 1
        version1[5] = 0
        assertNull(CompressedTextureCacheCodec.decode(version1, 8))

        // Corrupt version field (bytes 4..5) -> must reject cleanly.
        val wrongVersion = encoded.copyOf()
        wrongVersion[4] = (CompressedTextureCacheCodec.FORMAT_VERSION.toInt() + 1).toByte()
        assertNull(CompressedTextureCacheCodec.decode(wrongVersion, 8))

        // Corrupt magic header -> must reject cleanly.
        val wrongMagic = encoded.copyOf()
        wrongMagic[0] = 0
        assertNull(CompressedTextureCacheCodec.decode(wrongMagic, 8))

        // Truncated payload -> must reject cleanly.
        assertNull(CompressedTextureCacheCodec.decode(encoded.copyOf(encoded.size - 1), 8))

        // Uncompressed RGBA8 is never encoded by CompressedTextureCacheCodec.
        val rgba = TextureData(4, 4, false, listOf(ByteArray(64)), pixelFormat = TexturePixelFormat.RGBA8)
        assertNull(CompressedTextureCacheCodec.encode(rgba))
    }

    @Test
    fun fetcherCompressesInBackgroundAndReusesDiskCacheWithoutReEncoding() = runBlocking {
        val dir = Files.createTempDirectory("linkpoint-texcomp-cache").toFile()
        try {
            val id = UUID.randomUUID()
            val j2kBytes = J2kEncoder.encodeCodestream(
                pixels = ByteArray(16 * 16 * 4) { i -> if (i % 4 == 3) 255.toByte() else (i and 0xFF).toByte() },
                width = 16,
                height = 16,
                components = 4,
            )
            val httpCalls = AtomicInteger(0)
            val compressCalls = AtomicInteger(0)
            val countingCompressor = TextureBlockCompressor { rgba, w, h, fmt ->
                compressCalls.incrementAndGet()
                fakeCompressor.compressMipChain(rgba, w, h, fmt)
            }
            val http = FakeHttp { _, _ ->
                httpCalls.incrementAndGet()
                HttpResponse(200, j2kBytes)
            }
            val diskCache = DiskByteCache(dir, initialMaxBytes = 4L * 1024 * 1024)
            val profile = TextureCompressionProfile(
                opaqueFormat = TexturePixelFormat.ETC2_RGB8,
                alphaFormat = TexturePixelFormat.ETC2_EAC_RGBA8,
            )

            // First fetcher: downloads J2K, decodes, compresses to ETC2_RGB8, writes disk cache.
            val f1 = TextureFetcher(
                http = http,
                scope = this,
                capability = { "https://sim.test/GetTexture" },
                maxDimension = 64,
                diskCache = diskCache,
                generateCpuMipChain = false,
                blockCompressor = countingCompressor,
                initialCompressionProfile = profile,
            )
            assertTrue(f1.request(id))
            var first: TextureData? = null
            repeat(100) {
                first = f1.peek(id)
                if (first != null) return@repeat
                delay(10)
            }
            assertNotNull(first)
            val firstData = first!!
            assertEquals(TexturePixelFormat.ETC2_RGB8, firstData.pixelFormat)
            assertEquals(5, firstData.levels.size) // 16, 8, 4, 2, 1
            assertEquals(1, httpCalls.get())
            assertEquals(1, compressCalls.get())

            // UI preview helper awaitTexture() must still return uncompressed RGBA8 pixels!
            val uiPreview = f1.awaitTexture(id)
            assertNotNull(uiPreview)
            val previewData = uiPreview!!
            assertEquals(TexturePixelFormat.RGBA8, previewData.pixelFormat)
            assertEquals(16 * 16 * 4, previewData.levels[0].size)

            // Second fetcher sharing the same diskCache (even without capability): hits compressed disk cache
            // and skips both HTTP fetch and re-encoding!
            val f2 = TextureFetcher(
                http = http,
                scope = this,
                capability = { null },
                maxDimension = 64,
                diskCache = diskCache,
                generateCpuMipChain = false,
                blockCompressor = countingCompressor,
                initialCompressionProfile = profile,
            )
            assertTrue(f2.request(id))
            var second: TextureData? = null
            repeat(100) {
                second = f2.peek(id)
                if (second != null) return@repeat
                delay(10)
            }
            assertNotNull(second)
            val secondData = second!!
            assertEquals(TexturePixelFormat.ETC2_RGB8, secondData.pixelFormat)
            assertEquals(5, secondData.levels.size)
            assertEquals(1, httpCalls.get())
            assertEquals(1, compressCalls.get())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun configureCompressionEvictsIncompatibleCompletedEntries() = runBlocking {
        val fullId = UUID.randomUUID()
        val mipId = UUID.randomUUID()
        val j2kBytes = File(javaClass.getResource("/j2k/rev5.j2k")!!.toURI()).readBytes()
        val http = FakeHttp { _, _ -> HttpResponse(200, j2kBytes) }
        val profile = TextureCompressionProfile(
            opaqueFormat = TexturePixelFormat.ASTC_4X4,
            alphaFormat = TexturePixelFormat.ASTC_4X4,
        )
        val fetcher = TextureFetcher(
            http = http,
            scope = this,
            capability = { "https://sim.test/GetTexture" },
            maxDimension = 64,
            diskCache = null,
            generateCpuMipChain = false,
            blockCompressor = fakeCompressor,
            initialCompressionProfile = profile,
        )
        assertTrue(fetcher.request(fullId))
        assertTrue(fetcher.requestMip(mipId, targetMaxDimension = 32))
        repeat(100) {
            if (fetcher.peek(fullId) != null && fetcher.peekMip(mipId) != null) return@repeat
            delay(10)
        }
        assertEquals(TexturePixelFormat.ASTC_4X4, fetcher.peek(fullId)?.pixelFormat)
        assertEquals(TexturePixelFormat.ASTC_4X4, fetcher.peekMip(mipId)?.pixelFormat)
        assertTrue(fetcher.decodedFullBytes > 0L)
        assertTrue(fetcher.decodedMipBytes > 0L)

        // Switching to UNCOMPRESSED must evict completed compressed entries from both caches.
        fetcher.configureCompression(TextureCompressionProfile.UNCOMPRESSED, null)
        assertNull(fetcher.peek(fullId))
        assertNull(fetcher.peekMip(mipId))
        assertEquals(0L, fetcher.decodedFullBytes)
        assertEquals(0L, fetcher.decodedMipBytes)
    }

    @Test
    fun requestForDistancePartialDecodeSetsPreviewMipAndRetainsRawBytesWithoutDiskCache() = runBlocking {
        val id = UUID.randomUUID()
        val j2kBytes = File(javaClass.getResource("/j2k/rev5.j2k")!!.toURI()).readBytes()
        val httpCalls = AtomicInteger(0)
        val http = FakeHttp { _, _ ->
            httpCalls.incrementAndGet()
            HttpResponse(200, j2kBytes)
        }
        // rev5.j2k is 61x37: clampedTarget=32 discards 1 wavelet level vs maxDimension=64 (discard=0).
        val fetcher = TextureFetcher(
            http = http,
            scope = this,
            capability = { "https://sim.test/GetTexture" },
            maxDimension = 64,
            diskCache = null,
        )
        assertTrue(fetcher.requestForDistance(id, targetMaxDimension = 32))
        var partial: TextureData? = null
        repeat(100) {
            partial = fetcher.peek(id)
            if (partial != null) return@repeat
            delay(10)
        }
        assertNotNull(partial)
        val partialData = partial!!
        assertTrue("Partial distance decode must set isPreviewMip = true", partialData.isPreviewMip)
        assertEquals(32, partialData.targetMaxDimension)
        assertTrue("Partial decode must be smaller than full 61x37", maxOf(partialData.width, partialData.height) <= 32)
        assertEquals(1, httpCalls.get())

        // Promoting to full resolution must reuse retained in-memory raw bytes with zero extra HTTP fetches.
        assertTrue(fetcher.request(id))
        var full: TextureData? = null
        repeat(100) {
            val candidate = fetcher.peek(id)
            if (candidate != null && !candidate.isPreviewMip) {
                full = candidate
                return@repeat
            }
            delay(10)
        }
        assertNotNull(full)
        val fullData = full!!
        assertFalse("Full-resolution promotion must clear isPreviewMip", fullData.isPreviewMip)
        assertEquals(61, fullData.width)
        assertEquals(37, fullData.height)
        assertEquals("Promotion must reuse retained raw bytes without re-fetching", 1, httpCalls.get())
    }
}
