package app.linkpoint.core.image

import app.linkpoint.core.awaitIdle
import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.LegacySurfaceMaterial
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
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

/**
 * Behavioral unit tests for asynchronous luminance bump normal-map derivation
 * (`LUMINANCE_BUMP_BRIGHTNESS` / `LUMINANCE_BUMP_DARKNESS`) in [TextureFetcher] and
 * [CompressedTextureCacheCodec].
 */
class LuminanceBumpTextureFetcherTest {

    private fun rampJ2k(size: Int, levels: Int = 3): ByteArray {
        val pixels = ByteArray(size * size * 3)
        for (y in 0 until size) {
            for (x in 0 until size) {
                val lum = ((x * 255) / (size - 1)).coerceIn(0, 255).toByte()
                val o = (y * size + x) * 3
                pixels[o] = lum
                pixels[o + 1] = lum
                pixels[o + 2] = lum
            }
        }
        return J2kEncoder.encodeCodestream(pixels, size, size, components = 3, levels = levels)
    }

    private fun countingHttp(bodyForUrl: (String) -> ByteArray, counter: AtomicInteger): Http = object : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            counter.incrementAndGet()
            return HttpResponse(200, bodyForUrl(url))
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

    @Test
    fun luminanceBumpUsageHelperMapsOnlyBrightnessAndDarkness() {
        assertNull(LegacySurfaceMaterial.luminanceBumpUsage(LegacySurfaceMaterial.BUMP_NONE))
        assertEquals(
            TextureUsage.LUMINANCE_BUMP_BRIGHTNESS,
            LegacySurfaceMaterial.luminanceBumpUsage(LegacySurfaceMaterial.BUMP_BRIGHTNESS),
        )
        assertEquals(
            TextureUsage.LUMINANCE_BUMP_DARKNESS,
            LegacySurfaceMaterial.luminanceBumpUsage(LegacySurfaceMaterial.BUMP_DARKNESS),
        )
        assertNull(LegacySurfaceMaterial.luminanceBumpUsage(LegacySurfaceMaterial.BUMP_WOODGRAIN))
        assertNull(LegacySurfaceMaterial.luminanceBumpUsage(LegacySurfaceMaterial.BUMP_WEAVE))

        assertTrue(TextureUsage.LUMINANCE_BUMP_BRIGHTNESS.isLuminanceBump)
        assertTrue(TextureUsage.LUMINANCE_BUMP_DARKNESS.isLuminanceBump)
        assertTrue(TextureUsage.LUMINANCE_BUMP_BRIGHTNESS.isTangentNormalMap)
        assertTrue(TextureUsage.LUMINANCE_BUMP_DARKNESS.isTangentNormalMap)
        assertTrue(TextureUsage.TANGENT_NORMAL.isTangentNormalMap)
        assertFalse(TextureUsage.TANGENT_NORMAL.isLuminanceBump)
        assertFalse(TextureUsage.SRGB_COLOR.isTangentNormalMap)
        assertFalse(TextureUsage.LINEAR_DATA.isTangentNormalMap)
    }

    @Test
    fun compressedCacheCodecRoundTripsLuminanceBumpMipChainsWithUsageIsolation() {
        val levels = listOf(
            ByteArray(8 * 8 * 2) { (it * 7 + 13).toByte() },
            ByteArray(4 * 4 * 2) { (it * 5 + 3).toByte() },
            ByteArray(2 * 2 * 2) { (it * 3 + 1).toByte() },
            ByteArray(1 * 1 * 2) { 0x80.toByte() },
        )
        for (usage in listOf(TextureUsage.LUMINANCE_BUMP_BRIGHTNESS, TextureUsage.LUMINANCE_BUMP_DARKNESS)) {
            val data = TextureData(
                width = 8,
                height = 8,
                hasAlpha = false,
                levels = levels,
                pixelFormat = TexturePixelFormat.RG8,
                usage = usage,
                isTopDown = true,
            )
            assertTrue(CompressedTextureCacheCodec.isCacheableMipChain(data))
            val encoded = CompressedTextureCacheCodec.encode(data)
            assertNotNull(encoded)

            val decoded = CompressedTextureCacheCodec.decode(
                bytes = encoded!!,
                targetMaxDimension = 8,
            )
            assertNotNull(decoded)
            assertEquals(8, decoded!!.width)
            assertEquals(8, decoded.height)
            assertEquals(TexturePixelFormat.RG8, decoded.pixelFormat)
            assertEquals(usage, decoded.usage)
            assertTrue(decoded.isTopDown)
            assertEquals(levels.size, decoded.levels.size)
            for (i in levels.indices) {
                assertArrayEquals(levels[i], decoded.levels[i])
            }

            // Encoded usage wireId must match the specific luminance usage, never TANGENT_NORMAL or opposite polarity.
            val otherUsage = if (usage == TextureUsage.LUMINANCE_BUMP_BRIGHTNESS) {
                TextureUsage.LUMINANCE_BUMP_DARKNESS
            } else {
                TextureUsage.LUMINANCE_BUMP_BRIGHTNESS
            }
            assertTrue(decoded.usage != otherUsage)
            assertTrue(decoded.usage != TextureUsage.TANGENT_NORMAL)
        }
    }

    @Test
    fun fetcherDerivesCappedRg8LuminanceNormalMapUnderActiveAstcBlockCompression() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tmpDir: File = Files.createTempDirectory("lum-bump-fetcher-test").toFile()
        try {
            val j2k256 = rampJ2k(256, levels = 3)
            val id = UUID.randomUUID()
            val httpGets = AtomicInteger(0)
            val http = countingHttp({ j2k256 }, httpGets)

            val compressor = TextureBlockCompressor { rgbaTopDown, width, height, format, usage ->
                assertEquals(width * height * 4, rgbaTopDown.size)
                // Luminance bump RG8 normal packing must pass TANGENT_NORMAL (wireId 2) to native texcomp,
                // never the Kotlin-only luminance usage enum values.
                assertFalse("Native compressor must not see luminance usage directly", usage.isLuminanceBump)
                when (format) {
                    TexturePixelFormat.ASTC_4X4,
                    TexturePixelFormat.ETC2_RGB8,
                    TexturePixelFormat.ETC2_EAC_RGBA8,
                    -> listOf(ByteArray(format.mipLevelBytes(width, height).toInt()))

                    TexturePixelFormat.RG8 -> {
                        val rg8 = ByteArray(width * height * 2)
                        for (i in 0 until width * height) {
                            rg8[i * 2] = rgbaTopDown[i * 4]
                            rg8[i * 2 + 1] = rgbaTopDown[i * 4 + 1]
                        }
                        listOf(rg8)
                    }

                    else -> null
                }
            }

            val diskCache = DiskByteCache(File(tmpDir, "cache"), initialMaxBytes = 4L * 1024 * 1024)
            val fetcher = TextureFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                diskCache = diskCache,
                blockCompressor = compressor,
                initialCompressionProfile = TextureCompressionProfile(
                    opaqueFormat = TexturePixelFormat.ASTC_4X4,
                    alphaFormat = TexturePixelFormat.ASTC_4X4,
                ),
            )

            // 1. Request diffuse (block-compressed ASTC) + brightness & darkness luminance bump for the same UUID.
            assertTrue(fetcher.request(id, usage = TextureUsage.SRGB_COLOR))
            assertTrue(fetcher.request(id, usage = TextureUsage.LUMINANCE_BUMP_BRIGHTNESS))
            assertTrue(fetcher.request(id, usage = TextureUsage.LUMINANCE_BUMP_DARKNESS))
            scope.awaitIdle(timeoutMs = 10_000L, what = "diffuse + luminance bump decodes")

            val diffuse = fetcher.peek(id, TextureUsage.SRGB_COLOR)
            val bright = fetcher.peek(id, TextureUsage.LUMINANCE_BUMP_BRIGHTNESS)
            val dark = fetcher.peek(id, TextureUsage.LUMINANCE_BUMP_DARKNESS)
            assertNotNull("Diffuse texture must decode", diffuse)
            assertNotNull("Brightness luminance normal must decode", bright)
            assertNotNull("Darkness luminance normal must decode", dark)

            // Diffuse stays block-compressed at full resolution.
            assertEquals(TexturePixelFormat.ASTC_4X4, diffuse!!.pixelFormat)
            assertEquals(256, diffuse.width)
            assertEquals(256, diffuse.height)

            // Both luminance bumps are capped <= 128 px, RG8, top-down, with non-flat Sobel X gradient
            // and opposite brightness/darkness polarity.
            assertEquals(TexturePixelFormat.RG8, bright!!.pixelFormat)
            assertEquals(TexturePixelFormat.RG8, dark!!.pixelFormat)
            assertTrue("Brightness width capped <= 128, got ${bright.width}", bright.width <= LegacySurfaceMaterial.DEFAULT_LUMINANCE_MAX_DIM)
            assertTrue("Brightness height capped <= 128, got ${bright.height}", bright.height <= LegacySurfaceMaterial.DEFAULT_LUMINANCE_MAX_DIM)
            assertTrue(bright.isTopDown)
            assertTrue(dark.isTopDown)
            assertEquals(TextureUsage.LUMINANCE_BUMP_BRIGHTNESS, bright.usage)
            assertEquals(TextureUsage.LUMINANCE_BUMP_DARKNESS, dark.usage)

            val cx = bright.width / 2
            val cy = bright.height / 2
            val centerIdx = (cy * bright.width + cx) * 2
            val brightNx = (bright.levels[0][centerIdx].toInt() and 0xFF) - 128
            val darkNx = (dark.levels[0][centerIdx].toInt() and 0xFF) - 128
            assertTrue("Horizontal luminance ramp must produce non-zero nx (bright=$brightNx)", brightNx != 0)
            assertTrue(
                "Brightness ($brightNx) and darkness ($darkNx) must have opposite tangent-X polarity",
                (brightNx > 0 && darkNx < 0) || (brightNx < 0 && darkNx > 0),
            )

            // 2. Warm disk cache hit: a fresh fetcher with capability = { null } serves cached luminance bump
            // without any HTTP traffic.
            val coldHttpGets = AtomicInteger(0)
            val warmFetcher = TextureFetcher(
                http = countingHttp({ error("HTTP should not be called on warm cache hit") }, coldHttpGets),
                scope = scope,
                capability = { null },
                diskCache = diskCache,
                blockCompressor = compressor,
                initialCompressionProfile = TextureCompressionProfile(
                    opaqueFormat = TexturePixelFormat.ASTC_4X4,
                    alphaFormat = TexturePixelFormat.ASTC_4X4,
                ),
            )
            assertTrue(warmFetcher.request(id, usage = TextureUsage.LUMINANCE_BUMP_BRIGHTNESS))
            scope.awaitIdle(timeoutMs = 10_000L, what = "warm cache luminance bump load")
            val warmBright = warmFetcher.peek(id, TextureUsage.LUMINANCE_BUMP_BRIGHTNESS)
            assertNotNull("Warm disk cache should serve luminance bump without HTTP", warmBright)
            assertEquals(TexturePixelFormat.RG8, warmBright!!.pixelFormat)
            assertEquals(bright.width, warmBright.width)
            assertEquals(bright.height, warmBright.height)
            assertArrayEquals(bright.levels[0], warmBright.levels[0])
            assertEquals(0, coldHttpGets.get())
        } finally {
            scope.cancel()
            tmpDir.deleteRecursively()
        }
    }
}
