package app.linkpoint.viewer.world

import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.image.TextureBlockCompressor
import app.linkpoint.core.image.TextureCompressionProfile
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.viewer.world.shared.PriorityTextureLoadQueue
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class NativeJ2kDecoderCoalescingTest {
    @Test
    fun nativeJ2kDecoderDegradesGracefullyOnHostJvm() {
        assertFalse("liblinkpoint_j2k.so must report unavailable on host JVM", NativeJ2kDecoder.isAvailable)
        assertFalse("installIfAvailable must return false on host JVM", NativeJ2kDecoder.installIfAvailable())
        val j2k = J2kEncoder.encodeCodestream(
            pixels = ByteArray(16 * 16 * 3) { 0x55 },
            width = 16,
            height = 16,
            components = 3,
        )
        assertNull(
            NativeJ2kDecoder.decode(
                bytes = j2k,
                discardLevels = 0,
                maxSourcePixels = J2kDecoder.DEFAULT_MAX_SOURCE_PIXELS,
            ),
        )
    }

    @Test
    fun sharedTextureStreamerCoalescesHighPriorityAvatarDecodeAndCompression() = runBlocking {
        val j2kBytes = J2kEncoder.encodeCodestream(
            pixels = ByteArray(64 * 64 * 4) { idx -> if (idx % 4 == 3) 255.toByte() else (idx and 0xFF).toByte() },
            width = 64,
            height = 64,
            components = 4,
        )
        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(200, j2kBytes)

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(405, ByteArray(0))
        }
        val compressCalls = AtomicInteger(0)
        val compressor = TextureBlockCompressor { _, width, height, format, _ ->
            compressCalls.incrementAndGet()
            if (!format.isCompressed) return@TextureBlockCompressor null
            val out = ArrayList<ByteArray>()
            var w = width.coerceAtLeast(1)
            var h = height.coerceAtLeast(1)
            while (true) {
                out += ByteArray(format.mipLevelBytes(w, h).toInt())
                if (w <= 1 && h <= 1) break
                w = (w / 2).coerceAtLeast(1)
                h = (h / 2).coerceAtLeast(1)
            }
            out
        }
        val profile = TextureCompressionProfile(
            opaqueFormat = TexturePixelFormat.ASTC_4X4,
            alphaFormat = TexturePixelFormat.ASTC_4X4,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val fetcher = TextureFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.test/GetTexture" },
                maxDimension = 512,
                diskCache = null,
                generateCpuMipChain = false,
                blockCompressor = compressor,
                initialCompressionProfile = profile,
            )
            val texId = UUID.randomUUID()
            val _ = pool.textureStreamer.requestStreamAsync(
                fetcher = fetcher,
                id = texId,
                priorityTier = PriorityTextureLoadQueue.TIER_SELF_AVATAR,
                distanceSq = 1.0f,
                targetMaxDimension = 512,
                highPriority = true,
            )
            val dispatched = pool.textureStreamer.pumpAsyncStreams(fetcher, maxDispatches = 4)
            assertEquals(1, dispatched)

            val done = CompletableDeferred<app.linkpoint.core.image.TextureData>()
            assertTrue(
                fetcher.observeFullAsync(
                    id = texId,
                    targetMaxDimension = 512,
                    highPriority = true,
                    onReady = { val _ = done.complete(it) },
                    onFailed = { val _ = done.completeExceptionally(it) },
                ),
            )
            val decoded = done.await()
            assertEquals(64, decoded.width)
            assertEquals(64, decoded.height)
            assertEquals(TexturePixelFormat.ASTC_4X4, decoded.pixelFormat)
            assertEquals(
                "High-priority SharedTextureStreamer dispatch must not duplicate preview + full compression",
                1,
                compressCalls.get(),
            )
        } finally {
            pool.clear()
            scope.cancel()
        }
    }
}
