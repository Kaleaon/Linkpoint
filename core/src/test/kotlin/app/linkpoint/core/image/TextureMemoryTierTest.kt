package app.linkpoint.core.image

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.awaitIdle
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CompletableDeferred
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
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class TextureMemoryTierTest {
    private val gib = 1024L * 1024L * 1024L

    /** Build a minimal JPEG 2000 codestream containing SOC + SIZ with the given dimensions. */
    private fun minimalSizCodestream(width: Int, height: Int): ByteArray {
        val out = ByteArray(2 + 2 + 41)
        var p = 0
        // SOC (0xFF4F)
        out[p++] = 0xFF.toByte()
        out[p++] = 0x4F
        // SIZ (0xFF51), Lsiz = 41 (2 + 36 + 1 component * 3)
        out[p++] = 0xFF.toByte()
        out[p++] = 0x51
        out[p++] = 0x00
        out[p++] = 41
        // Rsiz = 0
        out[p++] = 0x00
        out[p++] = 0x00
        fun putU32(v: Int) {
            out[p++] = ((v ushr 24) and 0xFF).toByte()
            out[p++] = ((v ushr 16) and 0xFF).toByte()
            out[p++] = ((v ushr 8) and 0xFF).toByte()
            out[p++] = (v and 0xFF).toByte()
        }
        putU32(width) // xsiz
        putU32(height) // ysiz
        putU32(0) // xosiz
        putU32(0) // yosiz
        putU32(width) // xtsiz
        putU32(height) // ytsiz
        putU32(0) // xtosiz
        putU32(0) // ytosiz
        // Csiz = 1
        out[p++] = 0x00
        out[p++] = 0x01
        // Component 0: 8-bit unsigned, xr = 1, yr = 1
        out[p++] = 0x07
        out[p++] = 0x01
        out[p] = 0x01
        return out
    }

    private fun solid512J2k(): ByteArray {
        val w = 512
        val h = 512
        val rgb = ByteArray(w * h * 3)
        for (i in 0 until w * h) {
            rgb[i * 3] = 0x40
            rgb[i * 3 + 1] = 0x80.toByte()
            rgb[i * 3 + 2] = 0xC0.toByte()
        }
        return J2kEncoder.encodeCodestream(rgb, w, h, components = 3)
    }

    @Test
    fun classifySelectsConstrainedForLowRamSmallTotalMemOrLowMemoryClass() {
        assertEquals(
            TextureMemoryTier.CONSTRAINED,
            TextureMemoryTier.classify(isLowRamDevice = true, totalRamBytes = 12L * gib, memoryClassMb = 512),
        )
        assertEquals(
            TextureMemoryTier.CONSTRAINED,
            TextureMemoryTier.classify(isLowRamDevice = false, totalRamBytes = 4L * gib, memoryClassMb = 256),
        )
        assertEquals(
            TextureMemoryTier.CONSTRAINED,
            TextureMemoryTier.classify(isLowRamDevice = false, totalRamBytes = 3L * gib, memoryClassMb = 256),
        )
        assertEquals(
            TextureMemoryTier.CONSTRAINED,
            TextureMemoryTier.classify(isLowRamDevice = false, totalRamBytes = 6L * gib, memoryClassMb = 192),
        )
        assertEquals(
            TextureMemoryTier.CONSTRAINED,
            TextureMemoryTier.classify(isLowRamDevice = false, totalRamBytes = 6L * gib, memoryClassMb = 128),
        )
    }

    @Test
    fun classifySelectsStandardForCapableDevicesOrMissingTelemetry() {
        assertEquals(
            TextureMemoryTier.STANDARD,
            TextureMemoryTier.classify(isLowRamDevice = false, totalRamBytes = 4L * gib + 1L, memoryClassMb = 256),
        )
        assertEquals(
            TextureMemoryTier.STANDARD,
            TextureMemoryTier.classify(isLowRamDevice = false, totalRamBytes = 8L * gib, memoryClassMb = 256),
        )
        assertEquals(
            TextureMemoryTier.STANDARD,
            TextureMemoryTier.classify(isLowRamDevice = false, totalRamBytes = 0L, memoryClassMb = 0),
        )
        assertEquals(
            TextureMemoryTier.STANDARD,
            TextureMemoryTier.classify(isLowRamDevice = false, totalRamBytes = -1L, memoryClassMb = -1),
        )
    }

    @Test
    fun fromDeviceTierMapsConstrainedAndOtherTiersConsistently() {
        assertEquals(TextureMemoryTier.CONSTRAINED, TextureMemoryTier.fromDeviceTier(DeviceTier.CONSTRAINED))
        assertEquals(TextureMemoryTier.STANDARD, TextureMemoryTier.fromDeviceTier(DeviceTier.STANDARD))
        assertEquals(TextureMemoryTier.STANDARD, TextureMemoryTier.fromDeviceTier(DeviceTier.HIGH_END))
    }

    @Test
    fun constrainedTierConfiguresScaledFetcherLimits() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val http = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))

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
                tier = TextureMemoryTier.CONSTRAINED,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
            )
            assertEquals(256, TextureMemoryTier.CONSTRAINED.maxAllowedDimension)
            assertEquals(256, fetcher.tierMaxDimension)
            assertEquals(256, fetcher.maxDimension)
            assertEquals(12L * 1024 * 1024, fetcher.maxDecodedCacheBytes)
            assertEquals(3L * 1024 * 1024, fetcher.maxMipCacheBytes)
            assertEquals(2, fetcher.maxConcurrent)
            assertEquals(2, fetcher.maxAvatarConcurrent)
            assertEquals(1, fetcher.maxPreloadConcurrent)
            assertEquals(5, fetcher.httpConcurrencyLimit)
            assertEquals(16 * 1024 * 1024, fetcher.maxResponseBytes)
            assertEquals(4L * 1024 * 1024, fetcher.maxSourcePixels)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun standardTierPreservesAllExistingFetcherAndDecoderDefaults() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val http = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val standard = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.STANDARD,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
            )
            val defaultFetcher = TextureFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
            )
            assertEquals(TextureFetcher.MAX_SUPPORTED_DIMENSION, TextureMemoryTier.STANDARD.maxAllowedDimension)
            assertEquals(TextureFetcher.MAX_SUPPORTED_DIMENSION, standard.tierMaxDimension)
            assertEquals(512, standard.maxDimension)
            assertEquals(24L * 1024 * 1024, standard.maxDecodedCacheBytes)
            assertEquals(6L * 1024 * 1024, standard.maxMipCacheBytes)
            assertEquals(3, standard.maxConcurrent)
            assertEquals(3, standard.maxAvatarConcurrent)
            assertEquals(2, standard.maxPreloadConcurrent)
            assertEquals(8, standard.httpConcurrencyLimit)
            assertEquals(32 * 1024 * 1024, standard.maxResponseBytes)
            assertEquals(16L * 1024 * 1024, standard.maxSourcePixels)

            assertEquals(defaultFetcher.maxDimension, standard.maxDimension)
            assertEquals(defaultFetcher.maxDecodedCacheBytes, standard.maxDecodedCacheBytes)
            assertEquals(defaultFetcher.maxMipCacheBytes, standard.maxMipCacheBytes)
            assertEquals(defaultFetcher.maxConcurrent, standard.maxConcurrent)
            assertEquals(defaultFetcher.maxAvatarConcurrent, standard.maxAvatarConcurrent)
            assertEquals(defaultFetcher.maxPreloadConcurrent, standard.maxPreloadConcurrent)
            assertEquals(defaultFetcher.httpConcurrencyLimit, standard.httpConcurrencyLimit)
            assertEquals(defaultFetcher.maxResponseBytes, standard.maxResponseBytes)
            assertEquals(defaultFetcher.maxSourcePixels, standard.maxSourcePixels)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun constrainedTierClampsInitialOverrideAndRuntimeUpdatesWhileRespectingLowerAndHardwareLimits() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val http = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val constrained = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.CONSTRAINED,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                maxDimension = 512,
            )
            assertEquals(256, constrained.maxDimension)

            constrained.updateMaxDimension(1024)
            assertEquals(256, constrained.maxDimension)

            // User on a CONSTRAINED device can still lower the cap to 128px.
            constrained.updateMaxDimension(128)
            assertEquals(128, constrained.maxDimension)

            // Raising back up still stops at the 256px CONSTRAINED tier ceiling.
            constrained.updateMaxDimension(512)
            assertEquals(256, constrained.maxDimension)

            // Smaller GL_MAX_TEXTURE_SIZE takes precedence over tierMaxDimension.
            constrained.updateHardwareMaxDimension(128)
            assertEquals(128, constrained.maxDimension)
            constrained.updateHardwareMaxDimension(2048)
            assertEquals(256, constrained.maxDimension)

            // STANDARD tier preserves 512px initial cap and 1024px runtime ceiling.
            val standard = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.STANDARD,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                maxDimension = 512,
            )
            assertEquals(512, standard.maxDimension)
            standard.updateMaxDimension(1024)
            assertEquals(1024, standard.maxDimension)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun recommendedTargetDimensionRespectsConstrainedCapForNearbyAvatarsAndCloseObjects() {
        assertEquals(
            256,
            J2kHeader.recommendedTargetDimension(
                distanceMeters = 5f,
                boundingRadiusMeters = 1.0f,
                maxDimension = TextureMemoryTier.CONSTRAINED.maxDimension,
                isAvatarOrAttachment = true,
            ),
        )
        assertEquals(
            256,
            J2kHeader.recommendedTargetDimension(
                distanceMeters = 28f,
                boundingRadiusMeters = 1.0f,
                maxDimension = TextureMemoryTier.CONSTRAINED.maxDimension,
                isAvatarOrAttachment = true,
            ),
        )
        assertEquals(
            256,
            J2kHeader.recommendedTargetDimension(
                distanceMeters = 14f,
                boundingRadiusMeters = 1.5f,
                maxDimension = TextureMemoryTier.CONSTRAINED.maxDimension,
                isAvatarOrAttachment = false,
            ),
        )
        assertTrue(
            J2kHeader.recommendedTargetDimension(
                distanceMeters = 60f,
                boundingRadiusMeters = 1.0f,
                maxDimension = TextureMemoryTier.CONSTRAINED.maxDimension,
                isAvatarOrAttachment = false,
            ) <= 256,
        )
        assertEquals(
            512,
            J2kHeader.recommendedTargetDimension(
                distanceMeters = 10f,
                boundingRadiusMeters = 1.0f,
                maxDimension = TextureMemoryTier.STANDARD.maxDimension,
                isAvatarOrAttachment = true,
            ),
        )
        assertEquals(
            512,
            J2kHeader.recommendedTargetDimension(
                distanceMeters = 14f,
                boundingRadiusMeters = 1.5f,
                maxDimension = TextureMemoryTier.STANDARD.maxDimension,
                isAvatarOrAttachment = false,
            ),
        )
    }

    @Test
    fun parseSizEnforcesTierSourcePixelLimit() {
        val exact4Mp = minimalSizCodestream(2048, 2048)
        val over4Mp = minimalSizCodestream(2049, 2048)
        val over16Mp = minimalSizCodestream(4097, 4096)

        assertEquals(
            2048 to 2048,
            J2kDecoder.probeDimensions(exact4Mp, maxSourcePixels = TextureMemoryTier.CONSTRAINED.maxSourcePixels),
        )
        assertNull(
            "Over-4MP header must be rejected under CONSTRAINED limit",
            J2kDecoder.probeDimensions(over4Mp, maxSourcePixels = TextureMemoryTier.CONSTRAINED.maxSourcePixels),
        )
        assertEquals(
            2049 to 2048,
            J2kDecoder.probeDimensions(over4Mp, maxSourcePixels = TextureMemoryTier.STANDARD.maxSourcePixels),
        )
        assertNull(
            "Over-16MP header must be rejected under STANDARD limit",
            J2kDecoder.probeDimensions(over16Mp, maxSourcePixels = TextureMemoryTier.STANDARD.maxSourcePixels),
        )

        var caught: J2kException? = null
        try {
            val _ = J2kDecoder.decode(over4Mp, maxSourcePixels = TextureMemoryTier.CONSTRAINED.maxSourcePixels)
        } catch (e: J2kException) {
            caught = e
        }
        assertNotNull("Expected J2kException for >4MP image under CONSTRAINED limit", caught)
        assertEquals("Image is too large", caught!!.message)
    }

    @Test
    fun constrainedFetcherPasses16MiBHttpLimitCapsRgbaBuffersTo256KiBAndRejectsOver4Mp() = runBlocking {
        val j2k512 = solid512J2k()
        val over4MpHeader = minimalSizCodestream(2049, 2048)
        val tex512Id = UUID.randomUUID()
        val over4MpId = UUID.randomUUID()
        val observedLimits = CopyOnWriteArrayList<Int>()

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                observedLimits += maxResponseBytes
                return when {
                    url.contains(over4MpId.toString()) -> HttpResponse(200, over4MpHeader)
                    else -> HttpResponse(200, j2k512)
                }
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

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val constrained = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.CONSTRAINED,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                generateCpuMipChain = false,
            )
            assertTrue(constrained.request(tex512Id))
            assertTrue(constrained.request(over4MpId))
            scope.awaitIdle(timeoutMs = 5_000L, what = "constrained decode")

            val decoded = constrained.peek(tex512Id)
            assertNotNull(decoded)
            assertEquals(256, decoded!!.width)
            assertEquals(256, decoded.height)
            assertEquals(256 * 256 * 4, decoded.levels[0].size)

            val discard = J2kHeader.discardLevelsFor(j2k512, constrained.maxDimension)
            val img = J2kDecoder.decode(j2k512, discardLevels = discard, maxSourcePixels = constrained.maxSourcePixels)
            assertTrue(TextureOps.fromImage(img, generateCpuMipChain = false).levels[0].size <= 256 * 256 * 4)
            assertTrue(TextureOps.toTopDownRgba(img).rgba.size <= 256 * 256 * 4)

            val over4MpFailure = constrained.failure(over4MpId)
            assertTrue("Expected J2kException, got $over4MpFailure", over4MpFailure is J2kException)
            assertTrue(
                "All HTTP calls under CONSTRAINED must pass 16 MiB limit, got $observedLimits",
                observedLimits.isNotEmpty() && observedLimits.all { it == 16 * 1024 * 1024 },
            )

            observedLimits.clear()
            val standard = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.STANDARD,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                generateCpuMipChain = false,
            )
            val stdTexId = UUID.randomUUID()
            assertTrue(standard.request(stdTexId))
            scope.awaitIdle(timeoutMs = 5_000L, what = "standard decode")

            val stdDecoded = standard.peek(stdTexId)
            assertNotNull(stdDecoded)
            assertEquals(512, stdDecoded!!.width)
            assertEquals(512, stdDecoded.height)
            assertEquals(512 * 512 * 4, stdDecoded.levels[0].size)
            assertEquals(listOf(32 * 1024 * 1024), observedLimits.toList())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun constrainedFetcherCapsConcurrentHttpPermitsAtFive() = runBlocking {
        val j2k = J2kEncoder.encodeCodestream(ByteArray(16 * 16 * 3), 16, 16, components = 3)
        val inFlight = AtomicInteger(0)
        val maxObservedInFlight = AtomicInteger(0)
        val fiveInFlight = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val cur = inFlight.incrementAndGet()
                while (true) {
                    val prev = maxObservedInFlight.get()
                    if (cur <= prev || maxObservedInFlight.compareAndSet(prev, cur)) break
                }
                if (cur == 5) {
                    val _ = fiveInFlight.complete(Unit)
                }
                release.await()
                val _ = inFlight.decrementAndGet()
                return HttpResponse(200, j2k)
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

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val constrained = TextureFetcher.forMemoryTier(
                tier = TextureMemoryTier.CONSTRAINED,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                generateCpuMipChain = false,
            )
            val ids = List(8) { UUID.randomUUID() }
            ids.forEach { assertTrue(constrained.request(it)) }
            fiveInFlight.await()
            assertEquals(5, maxObservedInFlight.get())
            val _ = release.complete(Unit)
            scope.awaitIdle(timeoutMs = 5_000L, what = "all 8 constrained HTTP requests")
            assertEquals(5, maxObservedInFlight.get())
            ids.forEach { assertNotNull(constrained.peek(it)) }
        } finally {
            val _ = release.complete(Unit)
            scope.cancel()
        }
    }
}
