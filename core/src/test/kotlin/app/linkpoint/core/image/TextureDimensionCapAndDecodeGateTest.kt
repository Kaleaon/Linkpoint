package app.linkpoint.core.image

import app.linkpoint.core.awaitIdle
import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

class TextureDimensionCapAndDecodeGateTest {

    private fun solidJ2k(
        size: Int,
        components: Int = 3,
        levels: Int,
        r: Byte = 0x40,
        g: Byte = 0x80.toByte(),
        b: Byte = 0xC0.toByte(),
        a: Byte = 0xFF.toByte(),
    ): ByteArray {
        val pixels = ByteArray(size * size * components)
        for (i in 0 until size * size) {
            val o = i * components
            pixels[o] = r
            if (components >= 2) pixels[o + 1] = if (components == 2) a else g
            if (components >= 3) pixels[o + 2] = b
            if (components >= 4) pixels[o + 3] = a
        }
        return J2kEncoder.encodeCodestream(pixels, size, size, components = components, levels = levels)
    }

    private fun staticHttp(bodyForUrl: (String) -> ByteArray): Http = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(200, bodyForUrl(url))

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = HttpResponse(404, ByteArray(0))
    }

    @Test
    fun lowDwt1024TexturesAreCappedAt256AcrossUncompressedCompressedAndNormalPathsOnConstrainedTier() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val j2k1024Dwt0 = solidJ2k(1024, components = 3, levels = 0)
            val j2k1024Dwt1 = solidJ2k(1024, components = 3, levels = 1)
            val j2k1024NormalAlphaDwt0 = solidJ2k(
                size = 1024,
                components = 4,
                levels = 0,
                r = 0x80.toByte(),
                g = 0x80.toByte(),
                b = 0xFF.toByte(),
                a = 0x80.toByte(),
            )
            assertEquals(0, J2kHeader.decompositionLevels(j2k1024Dwt0))
            assertEquals(1, J2kHeader.decompositionLevels(j2k1024Dwt1))
            assertEquals(0, J2kHeader.decompositionLevels(j2k1024NormalAlphaDwt0))

            // Verify raw J2K decode with discard=2 still returns oversized images for low-DWT assets.
            assertEquals(1024, J2kDecoder.decode(j2k1024Dwt0, discardLevels = 2).width)
            assertEquals(512, J2kDecoder.decode(j2k1024Dwt1, discardLevels = 2).width)

            val id0 = UUID.randomUUID()
            val id1 = UUID.randomUUID()
            val idNormOpaque = UUID.randomUUID()
            val idNormAlpha = UUID.randomUUID()
            val http = staticHttp { url ->
                when {
                    id0.toString() in url -> j2k1024Dwt0
                    id1.toString() in url -> j2k1024Dwt1
                    idNormAlpha.toString() in url -> j2k1024NormalAlphaDwt0
                    else -> j2k1024Dwt0
                }
            }

            // 1. Uncompressed path on CONSTRAINED tier.
            val uncompressedFetcher = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.CONSTRAINED,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                generateCpuMipChain = true,
            )
            assertTrue(uncompressedFetcher.request(id0))
            assertTrue(uncompressedFetcher.request(id1))
            scope.awaitIdle(timeoutMs = 10_000L, what = "uncompressed low-DWT decodes")
            val unc0 = uncompressedFetcher.peek(id0)!!
            val unc1 = uncompressedFetcher.peek(id1)!!
            assertTrue("0-DWT uncompressed width must be <= 256, got ${unc0.width}", unc0.width <= 256)
            assertTrue("0-DWT uncompressed height must be <= 256, got ${unc0.height}", unc0.height <= 256)
            assertEquals(256, unc0.width)
            assertEquals(256, unc0.height)
            assertEquals(256 * 256 * 4, unc0.levels[0].size)
            assertEquals(256, unc1.width)
            assertEquals(256, unc1.height)
            assertEquals(256 * 256 * 4, unc1.levels[0].size)

            // 2. Block-compressed path on CONSTRAINED tier: compressor must receive <= 256x256 input.
            val observedCompressorWidths = mutableListOf<Int>()
            val observedCompressorHeights = mutableListOf<Int>()
            val compressor = TextureBlockCompressor { rgbaTopDown, width, height, format, _ ->
                synchronized(observedCompressorWidths) {
                    observedCompressorWidths += width
                    observedCompressorHeights += height
                }
                assertEquals(width * height * 4, rgbaTopDown.size)
                assertTrue("Block compressor must receive width <= 256, got $width", width <= 256)
                assertTrue("Block compressor must receive height <= 256, got $height", height <= 256)
                if (format.isCompressed) {
                    listOf(ByteArray(format.mipLevelBytes(width, height).toInt()))
                } else {
                    null
                }
            }
            val compressedFetcher = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.CONSTRAINED,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                generateCpuMipChain = false,
                blockCompressor = compressor,
                initialCompressionProfile = TextureCompressionProfile(
                    opaqueFormat = TexturePixelFormat.ETC2_RGB8,
                    alphaFormat = TexturePixelFormat.ETC2_EAC_RGBA8,
                ),
            )
            assertTrue(compressedFetcher.request(id0))
            assertTrue(compressedFetcher.request(id1))
            assertTrue(compressedFetcher.request(idNormOpaque, usage = TextureUsage.TANGENT_NORMAL))
            assertTrue(compressedFetcher.request(idNormAlpha, usage = TextureUsage.TANGENT_NORMAL))
            scope.awaitIdle(timeoutMs = 10_000L, what = "compressed and normal low-DWT decodes")

            val comp0 = compressedFetcher.peek(id0)!!
            val comp1 = compressedFetcher.peek(id1)!!
            assertEquals(TexturePixelFormat.ETC2_RGB8, comp0.pixelFormat)
            assertEquals(256, comp0.width)
            assertEquals(256, comp0.height)
            assertEquals(TexturePixelFormat.ETC2_RGB8, comp1.pixelFormat)
            assertEquals(256, comp1.width)
            assertEquals(256, comp1.height)

            // 3. Tangent-normal paths (opaque RG8 and alpha RGBA8) on CONSTRAINED tier.
            val normOpaque = compressedFetcher.peek(idNormOpaque, usage = TextureUsage.TANGENT_NORMAL)!!
            assertEquals(TexturePixelFormat.RG8, normOpaque.pixelFormat)
            assertEquals(256, normOpaque.width)
            assertEquals(256, normOpaque.height)
            assertEquals(256 * 256 * 2, normOpaque.levels[0].size)

            val normAlpha = compressedFetcher.peek(idNormAlpha, usage = TextureUsage.TANGENT_NORMAL)!!
            assertEquals(TexturePixelFormat.RGBA8, normAlpha.pixelFormat)
            assertEquals(256, normAlpha.width)
            assertEquals(256, normAlpha.height)
            assertEquals(256 * 256 * 4, normAlpha.levels[0].size)
            assertTrue(observedCompressorWidths.isNotEmpty())
            assertTrue(observedCompressorWidths.all { it <= 256 })
            assertTrue(observedCompressorHeights.all { it <= 256 })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun downsampleToMaxDimensionFastPathsWithinLimitAndRenormalizesTangentNormals() {
        // Fast path: images already within targetMaxDimension incur zero allocation / same reference.
        val small = J2kImage(64, 64, 3, ByteArray(64 * 64 * 3) { 42 })
        assertSame(small, TextureOps.downsampleToMaxDimension(small, targetMaxDimension = 64))
        assertSame(small, TextureOps.downsampleToMaxDimension(small, targetMaxDimension = 256))

        // Tangent-normal renormalization: combine (+0.6, 0, +0.8) and (-0.6, 0, +0.8) in a 2x2 block.
        // Linear average would be (0, 0, 0.8) -> B ~ 230; renormalized must be (0, 0, 1.0) -> (128, 128, 255).
        fun encodeChannel(v: Float): Byte = ((v * 0.5f + 0.5f) * 255f).roundToInt().coerceIn(0, 255).toByte()
        val posX = byteArrayOf(encodeChannel(0.6f), encodeChannel(0f), encodeChannel(0.8f), 100.toByte())
        val negX = byteArrayOf(encodeChannel(-0.6f), encodeChannel(0f), encodeChannel(0.8f), 200.toByte())
        val normalImg = J2kImage(
            width = 2,
            height = 2,
            components = 4,
            data = posX + negX + posX + negX,
        )
        val downsampled = TextureOps.downsampleToMaxDimension(
            img = normalImg,
            targetMaxDimension = 1,
            usage = TextureUsage.TANGENT_NORMAL,
        )
        assertEquals(1, downsampled.width)
        assertEquals(1, downsampled.height)
        assertEquals(4, downsampled.components)
        val nx = (downsampled.data[0].toInt() and 0xFF) / 255f * 2f - 1f
        val ny = (downsampled.data[1].toInt() and 0xFF) / 255f * 2f - 1f
        val nz = (downsampled.data[2].toInt() and 0xFF) / 255f * 2f - 1f
        val length = sqrt(nx * nx + ny * ny + nz * nz)
        assertTrue("Renormalized tangent normal must be unit length, got $length", abs(length - 1f) < 0.02f)
        assertTrue("Expected nz near 1.0 after renormalization, got $nz", nz > 0.98f)
        assertEquals(150, downsampled.data[3].toInt() and 0xFF)

        // Degenerate opposing vectors (+1, 0, 0) and (-1, 0, 0) must fall back to flat (0, 0, 1).
        val plusX = byteArrayOf(255.toByte(), 128.toByte(), 128.toByte())
        val minusX = byteArrayOf(0, 128.toByte(), 128.toByte())
        val degenerate = J2kImage(2, 2, 3, plusX + minusX + plusX + minusX)
        val fallback = TextureOps.downsampleToMaxDimension(degenerate, 1, TextureUsage.TANGENT_NORMAL)
        assertEquals(128, fallback.data[0].toInt() and 0xFF)
        assertEquals(128, fallback.data[1].toInt() and 0xFF)
        assertEquals(255, fallback.data[2].toInt() and 0xFF)

        // TextureOps.fromImage must also cap oversized inputs when targetMaxDimension < max(w, h).
        val bigRgba = J2kImage(512, 512, 3, ByteArray(512 * 512 * 3) { 0x55 })
        val fromImg = TextureOps.fromImage(bigRgba, generateCpuMipChain = false, targetMaxDimension = 128)
        assertEquals(128, fromImg.width)
        assertEquals(128, fromImg.height)
        assertEquals(128 * 128 * 4, fromImg.levels[0].size)
    }

    @Test
    fun headerCodInspectionPreventsFalsePreviewFlagsAndRedundantRedecodesForLowDwtAssets() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val j2k1024Dwt1 = solidJ2k(1024, components = 3, levels = 1)
            val j2k1024Dwt0 = solidJ2k(1024, components = 3, levels = 0)
            val jp2Sig = byteArrayOf(0, 0, 0, 12, 0x6A, 0x50, 0x20, 0x20, 0x0D, 0x0A, 0x87.toByte(), 0x0A)
            val jp2cBox = byteArrayOf(0, 0, 0, 0, 0x6A, 0x70, 0x32, 0x63) + j2k1024Dwt1

            assertEquals(1, J2kHeader.decompositionLevels(j2k1024Dwt1))
            assertEquals(1, J2kHeader.decompositionLevels(jp2Sig + jp2cBox))
            assertEquals(0, J2kHeader.decompositionLevels(j2k1024Dwt0))
            assertNull(J2kHeader.decompositionLevels(byteArrayOf(1, 2, 3, 4)))

            // 1024x1024 with 1 DWT level: both target=256 and max=384 yield effective 256x256.
            assertEquals(256 to 256, J2kHeader.effectiveDimensionsFor(j2k1024Dwt1, 256))
            assertEquals(256 to 256, J2kHeader.effectiveDimensionsFor(j2k1024Dwt1, 384))
            // Target=128 vs max=256 genuinely differs (128x128 vs 256x256).
            assertEquals(128 to 128, J2kHeader.effectiveDimensionsFor(j2k1024Dwt0, 128))
            assertEquals(256 to 256, J2kHeader.effectiveDimensionsFor(j2k1024Dwt0, 256))

            val decodeCount = AtomicInteger(0)
            val idDist = UUID.randomUUID()
            val idMip = UUID.randomUUID()
            val idPartial = UUID.randomUUID()
            val http = staticHttp { url ->
                if (idPartial.toString() in url) j2k1024Dwt0 else j2k1024Dwt1
            }

            J2kDecoder.installNativeDecoder { bytes, discardLevels, maxSourcePixels ->
                decodeCount.incrementAndGet()
                J2kDecoder.decodePureKotlin(bytes, discardLevels, maxSourcePixels)
            }
            try {
                // maxDimension = 384 with 1024x1024 (1-DWT): target=256 already reaches effective cap (256x256).
                val fetcher = TextureFetcher(
                    http = http,
                    scope = scope,
                    capability = { "https://sim.example/GetTexture" },
                    maxDimension = 384,
                    generateCpuMipChain = false,
                )

                // requestForDistance(target=256) must NOT flag isPreviewMip = true.
                assertTrue(fetcher.requestForDistance(idDist, targetMaxDimension = 256))
                scope.awaitIdle(timeoutMs = 10_000L, what = "requestForDistance low-DWT")
                val distTex = fetcher.peek(idDist)!!
                assertEquals(256, distTex.width)
                assertFalse("Low-DWT asset at effective cap must not be flagged isPreviewMip", distTex.isPreviewMip)

                // requestMip(target=256) must NOT flag isPreviewMip = true and must promote to fullCache
                // so a subsequent request() does not redundantly re-decode.
                val decodesBeforeMip = decodeCount.get()
                assertTrue(fetcher.requestMip(idMip, targetMaxDimension = 256))
                scope.awaitIdle(timeoutMs = 10_000L, what = "requestMip low-DWT")
                val mipTex = fetcher.peek(idMip)
                assertNotNull("Non-preview low-DWT preload must promote directly to fullCache", mipTex)
                assertFalse("Low-DWT preload at effective cap must not be flagged isPreviewMip", mipTex!!.isPreviewMip)
                val decodesAfterMip = decodeCount.get()
                assertEquals(decodesBeforeMip + 1, decodesAfterMip)

                // Subsequent request at same effective cap must not re-decode.
                assertTrue(fetcher.requestForDistance(idMip, targetMaxDimension = 256))
                scope.awaitIdle(timeoutMs = 5_000L, what = "repeat request after promoted mip")
                assertEquals(decodesAfterMip, decodeCount.get())

                // When target=128 is genuinely smaller than effectiveMax=256 on CONSTRAINED, isPreviewMip MUST be true.
                val constrainedFetcher = TextureFetcher.forMemoryTier(
                    tier = TextureMemoryTier.CONSTRAINED,
                    http = http,
                    scope = scope,
                    capability = { "https://sim.example/GetTexture" },
                    generateCpuMipChain = false,
                )
                assertTrue(constrainedFetcher.requestForDistance(idPartial, targetMaxDimension = 128))
                scope.awaitIdle(timeoutMs = 10_000L, what = "partial low-DWT decode")
                val partialTex = constrainedFetcher.peek(idPartial)!!
                assertEquals(128, partialTex.width)
                assertTrue("128px decode under 256px cap must remain a partial preview target", partialTex.isPreviewMip)
            } finally {
                J2kDecoder.installNativeDecoder(null)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun awaitTextureInCompressedModeRespectsWorldDecodeGateStagedBytesAndDimensionCap() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val cacheDir = File(System.getProperty("java.io.tmpdir"), "tex-await-gate-${UUID.randomUUID()}")
        try {
            val j2k1024Dwt0 = solidJ2k(1024, components = 3, levels = 0)
            // Keep maxStagedRawBytes tight enough that at most 1 raw buffer can stay staged in memory,
            // exercising disk-cache fallback for concurrent callers.
            val tightStagedLimit = j2k1024Dwt0.size.toLong() + 16L
            val diskCache = DiskByteCache(cacheDir, initialMaxBytes = 16L * 1024 * 1024)
            val http = staticHttp { j2k1024Dwt0 }
            val compressor = TextureBlockCompressor { _, _, _, _, _ ->
                throw AssertionError("awaitTexture must decode uncompressed RGBA8 without invoking block compressor")
            }

            val activeDecodes = AtomicInteger(0)
            val peakDecodes = AtomicInteger(0)
            val peakStagedBytes = AtomicLong(0L)
            val twoEntered = CountDownLatch(2)
            val releaseFirstBatch = CountDownLatch(1)

            val fetcher = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.CONSTRAINED,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                diskCache = diskCache,
                generateCpuMipChain = false,
                blockCompressor = compressor,
                initialCompressionProfile = TextureCompressionProfile(
                    opaqueFormat = TexturePixelFormat.ETC2_RGB8,
                    alphaFormat = TexturePixelFormat.ETC2_EAC_RGBA8,
                ),
                maxStagedRawBytes = tightStagedLimit,
            )

            J2kDecoder.installNativeDecoder { bytes, discardLevels, maxSourcePixels ->
                val cur = activeDecodes.incrementAndGet()
                peakDecodes.accumulateAndGet(cur, ::maxOf)
                peakStagedBytes.accumulateAndGet(fetcher.currentStagedRawBytes, ::maxOf)
                try {
                    twoEntered.countDown()
                    val _ = releaseFirstBatch.await(5, TimeUnit.SECONDS)
                    J2kDecoder.decodePureKotlin(bytes, discardLevels, maxSourcePixels)
                } finally {
                    activeDecodes.decrementAndGet()
                }
            }
            try {
                val ids = List(6) { UUID.randomUUID() }
                val deferreds = ids.map { id ->
                    async(Dispatchers.Default) { fetcher.awaitTexture(id) }
                }
                assertTrue(
                    "2 CONSTRAINED awaitTexture decodes must enter worldDecodeGate",
                    twoEntered.await(5, TimeUnit.SECONDS),
                )
                delay(75)
                assertEquals(
                    "CONSTRAINED worldDecodeGate must cap parallel awaitTexture decodes at 2",
                    2,
                    activeDecodes.get(),
                )
                assertEquals(
                    "Peak concurrent awaitTexture decodes must not exceed 2",
                    2,
                    peakDecodes.get(),
                )
                assertTrue(
                    "Staged raw bytes (${fetcher.currentStagedRawBytes}) must not exceed limit ($tightStagedLimit)",
                    fetcher.currentStagedRawBytes <= tightStagedLimit,
                )

                releaseFirstBatch.countDown()
                val results = deferreds.awaitAll()
                assertEquals(6, results.size)
                for (tex in results) {
                    assertNotNull("awaitTexture must succeed for each ID", tex)
                    assertEquals(TexturePixelFormat.RGBA8, tex!!.pixelFormat)
                    assertEquals(256, tex.width)
                    assertEquals(256, tex.height)
                    assertEquals(256 * 256 * 4, tex.levels[0].size)
                }
                assertTrue(
                    "Peak staged raw bytes (${peakStagedBytes.get()}) must stay within limit ($tightStagedLimit)",
                    peakStagedBytes.get() <= tightStagedLimit,
                )
                assertEquals(
                    "All staged raw bytes must be released in finally after awaitTexture completes",
                    0L,
                    fetcher.currentStagedRawBytes,
                )

                // Verify clear() (generation bump) aborts queued awaitTexture and releases staged bytes.
                val holdCancel = CountDownLatch(1)
                val cancelEntered = CountDownLatch(1)
                J2kDecoder.installNativeDecoder { bytes, discardLevels, maxSourcePixels ->
                    cancelEntered.countDown()
                    val _ = holdCancel.await(5, TimeUnit.SECONDS)
                    J2kDecoder.decodePureKotlin(bytes, discardLevels, maxSourcePixels)
                }
                val blockerId = UUID.randomUUID()
                val queuedId = UUID.randomUUID()
                val blockerJob = async(Dispatchers.Default) {
                    runCatching { fetcher.awaitTexture(blockerId) }
                }
                assertTrue(cancelEntered.await(5, TimeUnit.SECONDS))
                fetcher.clear()
                holdCancel.countDown()
                val _ = blockerJob.await()
                // After clear(), a fresh awaitTexture with a bumped generation must also leave staged bytes at 0.
                val postClearJob = async(Dispatchers.Default) {
                    try {
                        fetcher.awaitTexture(queuedId)
                    } catch (_: CancellationException) {
                        null
                    }
                }
                val postClearTex = postClearJob.await()
                assertNotNull(postClearTex)
                assertEquals(256, postClearTex!!.width)
                assertEquals(0L, fetcher.currentStagedRawBytes)
            } finally {
                releaseFirstBatch.countDown()
                J2kDecoder.installNativeDecoder(null)
            }
        } finally {
            scope.cancel()
            cacheDir.deleteRecursively()
        }
    }
}
