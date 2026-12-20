package app.linkpoint.core

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.image.CompressedTextureCacheCodec
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.image.TextureBlockCompressor
import app.linkpoint.core.image.TextureCompressionProfile
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.image.TextureUsage
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class TextureCompressionTest {
    private val fakeCompressor = TextureBlockCompressor { _, width, height, format, usage ->
        if (usage == TextureUsage.TANGENT_NORMAL && format.isCompressed) return@TextureBlockCompressor null
        if (!format.isCompressed && format != TexturePixelFormat.RG8 && usage != TextureUsage.TANGENT_NORMAL) {
            return@TextureBlockCompressor null
        }
        val out = ArrayList<ByteArray>()
        var w = width.coerceAtLeast(1)
        var h = height.coerceAtLeast(1)
        var level = 0
        while (true) {
            val size = format.mipLevelBytes(w, h).toInt()
            val bytes = ByteArray(size) { ((it + level + format.wireId.toInt() + usage.wireId.toInt()) and 0xFF).toByte() }
            out += bytes
            if (w <= 1 && h <= 1) break
            w = (w / 2).coerceAtLeast(1)
            h = (h / 2).coerceAtLeast(1)
            level++
        }
        out
    }

    // Completion-driven waits, same pattern as tangentNormalRoutesOpaqueToRg8... below:
    // observeFullAsync/observeMipAsync fire onReady/onFailed from the cache Deferred's
    // invokeOnCompletion, so the wakeup is decode completion itself, not a wall-clock
    // peek/delay poll with a hard iteration ceiling. The withTimeout in awaitObserved is
    // only a deadlock guard (matching the tangent-normal test); it is not the
    // synchronization mechanism. onFailed and the guard both carry fetcher.failure(id)
    // so a decode failure is distinguishable from a hang in the failure message.
    private fun observeFullDeferred(
        fetcher: TextureFetcher,
        id: UUID,
        targetMaxDimension: Int = fetcher.maxDimension,
        label: String,
    ): CompletableDeferred<TextureData> {
        val ready = CompletableDeferred<TextureData>()
        assertTrue(
            "$label: observeFullAsync must accept the request for $id",
            fetcher.observeFullAsync(
                id = id,
                targetMaxDimension = targetMaxDimension,
                onReady = { val _ = ready.complete(it) },
                onFailed = {
                    val _ = ready.completeExceptionally(
                        AssertionError("$label failed for $id (failure=${fetcher.failure(id)})", it),
                    )
                },
            ),
        )
        return ready
    }

    private fun observeMipDeferred(
        fetcher: TextureFetcher,
        id: UUID,
        targetMaxDimension: Int,
        label: String,
    ): CompletableDeferred<TextureData> {
        val ready = CompletableDeferred<TextureData>()
        assertTrue(
            "$label: observeMipAsync must accept the request for $id",
            fetcher.observeMipAsync(
                id = id,
                targetMaxDimension = targetMaxDimension,
                onReady = { val _ = ready.complete(it) },
                onFailed = {
                    val _ = ready.completeExceptionally(
                        AssertionError("$label failed for $id (failure=${fetcher.failure(id)})", it),
                    )
                },
            ),
        )
        return ready
    }

    private suspend fun CompletableDeferred<TextureData>.awaitObserved(
        fetcher: TextureFetcher,
        id: UUID,
        label: String,
    ): TextureData = try {
        withTimeout(5_000L) { await() }
    } catch (e: TimeoutCancellationException) {
        throw AssertionError("$label did not complete for $id (failure=${fetcher.failure(id)})", e)
    }

    private suspend fun awaitObservedFull(
        fetcher: TextureFetcher,
        id: UUID,
        targetMaxDimension: Int = fetcher.maxDimension,
        label: String,
    ): TextureData = observeFullDeferred(fetcher, id, targetMaxDimension, label).awaitObserved(fetcher, id, label)

    @Test
    fun codecRoundTripPreservesMetadataAndMipBytes() {
        val levels = fakeCompressor.compressMipChain(ByteArray(16 * 16 * 4), 16, 16, TexturePixelFormat.ASTC_4X4, TextureUsage.SRGB_COLOR)!!
        val original = TextureData(
            width = 16,
            height = 16,
            hasAlpha = true,
            levels = levels,
            isFullyTransparent = false,
            isPreviewMip = true,
            targetMaxDimension = 64,
            pixelFormat = TexturePixelFormat.ASTC_4X4,
            usage = TextureUsage.SRGB_COLOR,
            isTopDown = true,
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
        assertEquals(TextureUsage.SRGB_COLOR, decoded.usage)
        assertEquals(true, decoded.isTopDown)
        assertEquals(levels.size, decoded.levels.size)
        for (i in levels.indices) {
            assertArrayEquals(levels[i], decoded.levels[i])
        }
    }

    @Test
    fun codecInvalidatesWrongVersionOrCorruptedPayload() {
        assertEquals(3.toShort(), CompressedTextureCacheCodec.FORMAT_VERSION)
        assertEquals("v3", CompressedTextureCacheCodec.CACHE_VERSION_TAG)

        val levels = fakeCompressor.compressMipChain(ByteArray(8 * 8 * 4), 8, 8, TexturePixelFormat.ETC2_RGB8, TextureUsage.LINEAR_DATA)!!
        val original = TextureData(8, 8, false, levels, pixelFormat = TexturePixelFormat.ETC2_RGB8, usage = TextureUsage.LINEAR_DATA, isTopDown = true)
        val encoded = CompressedTextureCacheCodec.encode(original)!!

        // Version-1 and version-2 blobs must be rejected after bumping to version 3.
        val version1 = encoded.copyOf()
        version1[4] = 1
        version1[5] = 0
        assertNull(CompressedTextureCacheCodec.decode(version1, 8))

        val version2 = encoded.copyOf()
        version2[4] = 2
        version2[5] = 0
        assertNull(CompressedTextureCacheCodec.decode(version2, 8))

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
            val countingCompressor = TextureBlockCompressor { rgba, w, h, fmt, usage ->
                compressCalls.incrementAndGet()
                fakeCompressor.compressMipChain(rgba, w, h, fmt, usage)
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
            val firstData = awaitObservedFull(f1, id, label = "first compressed fetch")
            assertNotNull(firstData)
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
            val secondData = awaitObservedFull(f2, id, label = "disk-cache compressed fetch")
            assertNotNull(secondData)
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
        val fullReady = observeFullDeferred(fetcher, fullId, label = "full compressed fetch")
        val mipReady = observeMipDeferred(fetcher, mipId, targetMaxDimension = 32, label = "mip compressed fetch")
        fullReady.awaitObserved(fetcher, fullId, "full compressed fetch")
        mipReady.awaitObserved(fetcher, mipId, "mip compressed fetch")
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
        val partialData = awaitObservedFull(fetcher, id, targetMaxDimension = 32, label = "partial distance decode")
        assertNotNull(partialData)
        assertTrue("Partial distance decode must set isPreviewMip = true", partialData.isPreviewMip)
        assertEquals(32, partialData.targetMaxDimension)
        assertTrue("Partial decode must be smaller than full 61x37", maxOf(partialData.width, partialData.height) <= 32)
        assertEquals(1, httpCalls.get())

        // Promoting to full resolution must reuse retained in-memory raw bytes with zero extra HTTP fetches.
        val fullData = awaitObservedFull(fetcher, id, label = "full-resolution promotion")
        assertNotNull(fullData)
        assertFalse("Full-resolution promotion must clear isPreviewMip", fullData.isPreviewMip)
        assertEquals(61, fullData.width)
        assertEquals(37, fullData.height)
        assertEquals("Promotion must reuse retained raw bytes without re-fetching", 1, httpCalls.get())
    }

    @Test
    fun compressedCacheKeySeparatesTextureUsageForSameUuid() = runBlocking {
        val id = UUID.randomUUID()
        val fetcher = TextureFetcher(
            http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) },
            scope = this,
            capability = { null },
        )
        val profile = TextureCompressionProfile(
            opaqueFormat = TexturePixelFormat.ASTC_4X4,
            alphaFormat = TexturePixelFormat.ASTC_4X4,
        )
        val srgbKey = fetcher.compressedCacheKeyFor(id, 512, isPreview = false, profile = profile, usage = TextureUsage.SRGB_COLOR)
        val linearKey = fetcher.compressedCacheKeyFor(id, 512, isPreview = false, profile = profile, usage = TextureUsage.LINEAR_DATA)
        val normalKey = fetcher.compressedCacheKeyFor(id, 512, isPreview = false, profile = profile, usage = TextureUsage.TANGENT_NORMAL)

        assertNotEquals(srgbKey, linearKey)
        assertNotEquals(srgbKey, normalKey)
        assertNotEquals(linearKey, normalKey)
        assertTrue(srgbKey.contains("v3"))
        assertTrue(srgbKey.contains("srgb"))
        assertTrue(linearKey.contains("lin"))
        assertTrue(normalKey.contains("norm"))
    }

    @Test
    fun rg8MemoryAccountingIsHalfOfRgba8() {
        assertEquals(2L * 16L * 16L, TexturePixelFormat.RG8.mipLevelBytes(16, 16))
        val rg8Levels = fakeCompressor.compressMipChain(ByteArray(16 * 16 * 4), 16, 16, TexturePixelFormat.RG8, TextureUsage.TANGENT_NORMAL)!!
        val rgbaLevels = fakeCompressor.compressMipChain(ByteArray(16 * 16 * 4), 16, 16, TexturePixelFormat.RGBA8, TextureUsage.TANGENT_NORMAL)!!
        val rg8Data = TextureData(16, 16, false, rg8Levels, pixelFormat = TexturePixelFormat.RG8, usage = TextureUsage.TANGENT_NORMAL, isTopDown = true)
        val rgbaData = TextureData(16, 16, true, rgbaLevels, pixelFormat = TexturePixelFormat.RGBA8, usage = TextureUsage.TANGENT_NORMAL, isTopDown = true)

        assertEquals(TextureEviction.gpuBytes(rgbaData) / 2L, TextureEviction.gpuBytes(rg8Data))
        // RG8 and top-down TANGENT_NORMAL RGBA8 must round-trip cleanly through CompressedTextureCacheCodec.
        val rg8Decoded = CompressedTextureCacheCodec.decode(CompressedTextureCacheCodec.encode(rg8Data)!!, 16)!!
        assertEquals(TexturePixelFormat.RG8, rg8Decoded.pixelFormat)
        assertEquals(TextureUsage.TANGENT_NORMAL, rg8Decoded.usage)
        assertTrue(rg8Decoded.isTopDown)
        val rgbaNormalDecoded = CompressedTextureCacheCodec.decode(CompressedTextureCacheCodec.encode(rgbaData)!!, 16)!!
        assertEquals(TexturePixelFormat.RGBA8, rgbaNormalDecoded.pixelFormat)
        assertEquals(TextureUsage.TANGENT_NORMAL, rgbaNormalDecoded.usage)
        assertTrue(rgbaNormalDecoded.isTopDown)
    }

    @Test
    fun tangentNormalRoutesOpaqueToRg8AndAlphaToRgba8WithoutBlockCompression() = runBlocking {
        val opaqueId = UUID.randomUUID()
        val alphaId = UUID.randomUUID()
        val opaquePixels = ByteArray(16 * 16 * 4) { i ->
            when (i % 4) {
                0 -> 128.toByte()
                1 -> 128.toByte()
                2 -> 255.toByte()
                else -> 255.toByte()
            }
        }
        val alphaPixels = opaquePixels.copyOf().also { it[3] = 120.toByte() }
        val opaqueJ2k = J2kEncoder.encodeCodestream(opaquePixels, 16, 16, components = 4)
        val alphaJ2k = J2kEncoder.encodeCodestream(alphaPixels, 16, 16, components = 4)

        val blockCompressedFormatsSeen = ArrayList<TexturePixelFormat>()
        val recordingCompressor = TextureBlockCompressor { rgba, w, h, fmt, usage ->
            if (fmt.isCompressed) blockCompressedFormatsSeen += fmt
            fakeCompressor.compressMipChain(rgba, w, h, fmt, usage)
        }
        val http = FakeHttp { url, _ ->
            val bytes = if (url.contains(alphaId.toString())) alphaJ2k else opaqueJ2k
            HttpResponse(200, bytes)
        }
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
            blockCompressor = recordingCompressor,
            initialCompressionProfile = profile,
        )

        val opaqueReady = CompletableDeferred<TextureData>()
        val alphaReady = CompletableDeferred<TextureData>()
        assertTrue(
            fetcher.observeFullAsync(
                id = opaqueId,
                usage = TextureUsage.TANGENT_NORMAL,
                onReady = { val _ = opaqueReady.complete(it) },
                onFailed = { val _ = opaqueReady.completeExceptionally(AssertionError("opaque normal decode failed")) },
            ),
        )
        assertTrue(
            fetcher.observeFullAsync(
                id = alphaId,
                usage = TextureUsage.TANGENT_NORMAL,
                onReady = { val _ = alphaReady.complete(it) },
                onFailed = { val _ = alphaReady.completeExceptionally(AssertionError("alpha normal decode failed")) },
            ),
        )
        val opaque = withTimeout(5_000L) { opaqueReady.await() }
        val alpha = withTimeout(5_000L) { alphaReady.await() }
        assertEquals(TexturePixelFormat.RG8, opaque.pixelFormat)
        assertEquals(TextureUsage.TANGENT_NORMAL, opaque.usage)
        assertTrue(opaque.isTopDown)
        assertEquals(5, opaque.levels.size)

        assertEquals(TexturePixelFormat.RGBA8, alpha.pixelFormat)
        assertEquals(TextureUsage.TANGENT_NORMAL, alpha.usage)
        assertTrue(alpha.hasAlpha)
        assertTrue(alpha.isTopDown)
        assertEquals(5, alpha.levels.size)

        assertTrue("TANGENT_NORMAL must never invoke ASTC/ETC2 block compression", blockCompressedFormatsSeen.isEmpty())

        // Requesting the same opaqueId as SRGB_COLOR must coexist cleanly in TextureFetcher's cache.
        val srgbReady = CompletableDeferred<TextureData>()
        assertTrue(
            fetcher.observeFullAsync(
                id = opaqueId,
                usage = TextureUsage.SRGB_COLOR,
                onReady = { val _ = srgbReady.complete(it) },
                onFailed = { val _ = srgbReady.completeExceptionally(AssertionError("srgb decode failed")) },
            ),
        )
        val srgb = withTimeout(5_000L) { srgbReady.await() }
        assertEquals(TexturePixelFormat.ASTC_4X4, srgb.pixelFormat)
        assertEquals(TextureUsage.SRGB_COLOR, srgb.usage)
        assertEquals(TexturePixelFormat.RG8, fetcher.peek(opaqueId, TextureUsage.TANGENT_NORMAL)?.pixelFormat)
    }

    @Test
    fun requestAvatarProgressiveAndRedundantUpgradesCoalesceCompressionPasses() = runBlocking {
        val id = UUID.randomUUID()
        val j2kBytes = J2kEncoder.encodeCodestream(
            pixels = ByteArray(64 * 64 * 4) { i -> if (i % 4 == 3) 255.toByte() else (i and 0xFF).toByte() },
            width = 64,
            height = 64,
            components = 4,
        )
        val compressCalls = AtomicInteger(0)
        val countingCompressor = TextureBlockCompressor { rgba, w, h, fmt, usage ->
            compressCalls.incrementAndGet()
            fakeCompressor.compressMipChain(rgba, w, h, fmt, usage)
        }
        val http = FakeHttp { _, _ -> HttpResponse(200, j2kBytes) }
        val profile = TextureCompressionProfile(
            opaqueFormat = TexturePixelFormat.ETC2_RGB8,
            alphaFormat = TexturePixelFormat.ETC2_EAC_RGBA8,
        )
        val fetcher = TextureFetcher(
            http = http,
            scope = this,
            capability = { "https://sim.test/GetTexture" },
            maxDimension = 512,
            diskCache = null,
            generateCpuMipChain = false,
            blockCompressor = countingCompressor,
            initialCompressionProfile = profile,
        )

        // Coalesced requestAvatarProgressive must perform only one decode/compress pass.
        val ready = CompletableDeferred<TextureData>()
        assertTrue(fetcher.requestAvatarProgressive(id, targetMaxDimension = 128))
        assertTrue(
            fetcher.observeFullAsync(
                id = id,
                targetMaxDimension = 128,
                highPriority = true,
                onReady = { val _ = ready.complete(it) },
                onFailed = { val _ = ready.completeExceptionally(it) },
            ),
        )
        val first = ready.await()
        assertEquals(64, first.width)
        assertEquals(64, first.height)
        assertFalse(first.isPreviewMip)
        assertEquals(1, compressCalls.get())

        // Subsequent distance upgrade to 512 on an already full-resolution 64x64 texture must not re-compress.
        val upgraded = CompletableDeferred<TextureData>()
        assertTrue(
            fetcher.observeFullAsync(
                id = id,
                targetMaxDimension = 512,
                highPriority = true,
                onReady = { val _ = upgraded.complete(it) },
                onFailed = { val _ = upgraded.completeExceptionally(it) },
            ),
        )
        val second = upgraded.await()
        assertEquals(64, second.width)
        assertEquals(64, second.height)
        assertEquals("Full-res texture must not re-run compressMipChain on higher targetDim", 1, compressCalls.get())
    }
}
