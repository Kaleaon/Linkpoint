package app.linkpoint.core.scene

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.audio.SoundFetcher
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.image.J2kException
import app.linkpoint.core.net.CapabilityAssetCache
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.Deflater

class AssetStreamingTierTest {
    private val gib = 1024L * 1024L * 1024L

    private class StubHttp(
        private val onGet: suspend (url: String, maxResponseBytes: Int) -> HttpResponse = { _, _ ->
            HttpResponse(404, ByteArray(0))
        },
        private val onPost: suspend (url: String, maxResponseBytes: Int) -> HttpResponse = { _, _ ->
            HttpResponse(404, ByteArray(0))
        },
    ) : Http {
        override suspend fun get(
            url: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = onGet(url, maxResponseBytes)

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = onPost(url, maxResponseBytes)
    }

    private class LlsdBinBuilder {
        private val out = ByteArrayOutputStream()
        fun raw(vararg b: Int) = apply { b.forEach { out.write(it) } }
        fun i32(v: Int) = apply { out.write(ByteBuffer.allocate(4).putInt(v).array()) }
        fun key(k: String) = apply {
            raw('k'.code).i32(k.length)
            out.write(k.toByteArray())
        }
        fun int(v: Int) = apply { raw('i'.code).i32(v) }
        fun real(v: Double) = apply {
            raw('r'.code)
            out.write(ByteBuffer.allocate(8).putDouble(v).array())
        }
        fun bin(b: ByteArray) = apply {
            raw('b'.code).i32(b.size)
            out.write(b)
        }
        fun map(n: Int) = raw('{'.code).i32(n)
        fun endMap() = raw('}'.code)
        fun arr(n: Int) = raw('['.code).i32(n)
        fun endArr() = raw(']'.code)
        fun bytes(): ByteArray = out.toByteArray()
    }

    private fun u16s(vararg v: Int): ByteArray {
        val o = ByteArrayOutputStream()
        for (x in v) {
            o.write(x and 0xFF)
            o.write(x ushr 8)
        }
        return o.toByteArray()
    }

    private fun deflate(b: ByteArray): ByteArray {
        val d = Deflater()
        d.setInput(b)
        d.finish()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(1024)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        d.end()
        return out.toByteArray()
    }

    private fun submeshBytes(tris: IntArray): ByteArray {
        val verts = intArrayOf(0, 0, 0, 65535, 0, 0, 0, 65535, 0, 65535, 65535, 0)
        return LlsdBinBuilder().arr(1).map(5)
            .key("Position").bin(u16s(*verts))
            .key("Normal").bin(u16s(32768, 32768, 65535, 32768, 32768, 65535, 32768, 32768, 65535, 32768, 32768, 65535))
            .key("TexCoord0").bin(u16s(0, 0, 65535, 0, 0, 65535, 65535, 65535))
            .key("TriangleList").bin(u16s(*tris))
            .key("PositionDomain").map(2)
            .key("Min").arr(3).real(-0.5).real(-0.5).real(-0.5).endArr()
            .key("Max").arr(3).real(0.5).real(0.5).real(0.5).endArr()
            .endMap().endMap().endArr().bytes()
    }

    private fun twoLodMeshAsset(): ByteArray {
        val high = deflate(submeshBytes(intArrayOf(0, 1, 2, 1, 3, 2)))
        val low = deflate(submeshBytes(intArrayOf(0, 1, 2)))
        val header = LlsdBinBuilder().map(2)
            .key("high_lod").map(2).key("offset").int(0).key("size").int(high.size).endMap()
            .key("lowest_lod").map(2).key("offset").int(high.size).key("size").int(low.size).endMap()
            .endMap().bytes()
        return header + high + low
    }

    private fun minimalSizCodestream(width: Int, height: Int): ByteArray {
        val out = ByteArray(2 + 2 + 41)
        var p = 0
        out[p++] = 0xFF.toByte()
        out[p++] = 0x4F
        out[p++] = 0xFF.toByte()
        out[p++] = 0x51
        out[p++] = 0x00
        out[p++] = 41
        out[p++] = 0x00
        out[p++] = 0x00
        fun putU32(v: Int) {
            out[p++] = ((v ushr 24) and 0xFF).toByte()
            out[p++] = ((v ushr 16) and 0xFF).toByte()
            out[p++] = ((v ushr 8) and 0xFF).toByte()
            out[p++] = (v and 0xFF).toByte()
        }
        putU32(width)
        putU32(height)
        putU32(0)
        putU32(0)
        putU32(width)
        putU32(height)
        putU32(0)
        putU32(0)
        out[p++] = 0x00
        out[p++] = 0x01
        out[p++] = 0x07
        out[p++] = 0x01
        out[p] = 0x01
        return out
    }

    @Test
    fun fromDeviceTierAndClassifyMapConstrainedAndStandardConsistently() {
        assertEquals(AssetStreamingTier.CONSTRAINED, AssetStreamingTier.fromDeviceTier(DeviceTier.CONSTRAINED))
        assertEquals(AssetStreamingTier.STANDARD, AssetStreamingTier.fromDeviceTier(DeviceTier.STANDARD))
        assertEquals(AssetStreamingTier.STANDARD, AssetStreamingTier.fromDeviceTier(DeviceTier.HIGH_END))

        assertEquals(
            AssetStreamingTier.CONSTRAINED,
            AssetStreamingTier.classify(isLowRamDevice = true, totalRamBytes = 8L * gib, memoryClassMb = 512),
        )
        assertEquals(
            AssetStreamingTier.CONSTRAINED,
            AssetStreamingTier.classify(isLowRamDevice = false, totalRamBytes = 4L * gib, memoryClassMb = 256),
        )
        assertEquals(
            AssetStreamingTier.CONSTRAINED,
            AssetStreamingTier.classify(isLowRamDevice = false, totalRamBytes = 6L * gib, memoryClassMb = 192),
        )
        assertEquals(
            AssetStreamingTier.STANDARD,
            AssetStreamingTier.classify(isLowRamDevice = false, totalRamBytes = 8L * gib, memoryClassMb = 256),
        )
        assertEquals(
            AssetStreamingTier.STANDARD,
            AssetStreamingTier.classify(isLowRamDevice = false, totalRamBytes = 0L, memoryClassMb = 0),
        )
    }

    @Test
    fun standardTierPreservesExactLegacyDefaultsAcrossAllNonTextureFetchers() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val http = StubHttp()
            val cap = { "https://sim.example/cap" }

            val meshStd = MeshFetcher.forStreamingTier(AssetStreamingTier.STANDARD, http, scope, cap)
            val meshDef = MeshFetcher(http, scope, cap)
            assertEquals(meshDef.maxConcurrent, meshStd.maxConcurrent)
            assertEquals(meshDef.maxPriorityConcurrent, meshStd.maxPriorityConcurrent)
            assertEquals(meshDef.maxDecodeConcurrent, meshStd.maxDecodeConcurrent)
            assertEquals(meshDef.maxPriorityDecodeConcurrent, meshStd.maxPriorityDecodeConcurrent)
            assertEquals(meshDef.maxResponseBytes, meshStd.maxResponseBytes)
            assertEquals(meshDef.maxInflatedBytes, meshStd.maxInflatedBytes)
            assertEquals(6, meshStd.maxConcurrent)
            assertEquals(3, meshStd.maxPriorityConcurrent)
            assertEquals(4, meshStd.maxDecodeConcurrent)
            assertEquals(2, meshStd.maxPriorityDecodeConcurrent)
            assertEquals(32 * 1024 * 1024, meshStd.maxResponseBytes)
            assertEquals(32 * 1024 * 1024, meshStd.maxInflatedBytes)

            val sculptStd = SculptFetcher.forStreamingTier(AssetStreamingTier.STANDARD, http, scope, cap)
            val sculptDef = SculptFetcher(http, scope, cap)
            assertEquals(sculptDef.maxConcurrent, sculptStd.maxConcurrent)
            assertEquals(sculptDef.maxPriorityConcurrent, sculptStd.maxPriorityConcurrent)
            assertEquals(sculptDef.maxResponseBytes, sculptStd.maxResponseBytes)
            assertEquals(sculptDef.maxSourcePixels, sculptStd.maxSourcePixels)
            assertEquals(2, sculptStd.maxConcurrent)
            assertEquals(32 * 1024 * 1024, sculptStd.maxResponseBytes)
            assertEquals(J2kDecoder.DEFAULT_MAX_SOURCE_PIXELS, sculptStd.maxSourcePixels)

            val matStd = MaterialFetcher.forStreamingTier(AssetStreamingTier.STANDARD, http, scope, cap)
            val matDef = MaterialFetcher(http, scope, cap)
            assertEquals(matDef.maxConcurrent, matStd.maxConcurrent)
            assertEquals(matDef.maxPriorityConcurrent, matStd.maxPriorityConcurrent)
            assertEquals(matDef.maxResponseBytes, matStd.maxResponseBytes)

            val legacyStd = LegacyMaterialFetcher.forStreamingTier(AssetStreamingTier.STANDARD, http, scope, cap)
            val legacyDef = LegacyMaterialFetcher(http, scope, cap)
            assertEquals(legacyDef.maxConcurrent, legacyStd.maxConcurrent)
            assertEquals(legacyDef.maxBatchSize, legacyStd.maxBatchSize)
            assertEquals(legacyDef.maxResponseBytes, legacyStd.maxResponseBytes)
            assertEquals(Caps.MAX_CAPABILITY_RESPONSE_BYTES, legacyStd.maxResponseBytes)

            val animStd = AnimFetcher.forStreamingTier(AssetStreamingTier.STANDARD, http, scope, cap)
            val animDef = AnimFetcher(http, scope, cap)
            assertEquals(animDef.maxConcurrent, animStd.maxConcurrent)
            assertEquals(animDef.maxPriorityConcurrent, animStd.maxPriorityConcurrent)
            assertEquals(animDef.maxResponseBytes, animStd.maxResponseBytes)

            val soundStd = SoundFetcher.forStreamingTier(AssetStreamingTier.STANDARD, http, scope, cap)
            val soundDef = SoundFetcher(http, scope, cap)
            assertEquals(soundDef.maxConcurrent, soundStd.maxConcurrent)
            assertEquals(soundDef.maxBytesPerSound, soundStd.maxBytesPerSound)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun constrainedTierScalesAllNonTextureFetchers() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val http = StubHttp()
            val cap = { "https://sim.example/cap" }

            val mesh = MeshFetcher.forStreamingTier(AssetStreamingTier.CONSTRAINED, http, scope, cap)
            assertEquals(2, mesh.maxConcurrent)
            assertEquals(1, mesh.maxPriorityConcurrent)
            assertEquals(1, mesh.maxDecodeConcurrent)
            assertEquals(1, mesh.maxPriorityDecodeConcurrent)
            assertEquals(16 * 1024 * 1024, mesh.maxResponseBytes)
            assertEquals(16 * 1024 * 1024, mesh.maxInflatedBytes)

            val sculpt = SculptFetcher.forStreamingTier(AssetStreamingTier.CONSTRAINED, http, scope, cap)
            assertEquals(1, sculpt.maxConcurrent)
            assertEquals(1, sculpt.maxPriorityConcurrent)
            assertEquals(16 * 1024 * 1024, sculpt.maxResponseBytes)
            assertEquals(J2kDecoder.CONSTRAINED_MAX_SOURCE_PIXELS, sculpt.maxSourcePixels)

            val material = MaterialFetcher.forStreamingTier(AssetStreamingTier.CONSTRAINED, http, scope, cap)
            assertEquals(2, material.maxConcurrent)
            assertEquals(1, material.maxPriorityConcurrent)
            assertEquals(8 * 1024 * 1024, material.maxResponseBytes)

            val legacy = LegacyMaterialFetcher.forStreamingTier(AssetStreamingTier.CONSTRAINED, http, scope, cap)
            assertEquals(1, legacy.maxConcurrent)
            assertEquals(32, legacy.maxBatchSize)
            assertEquals(512 * 1024, legacy.maxResponseBytes)

            val anim = AnimFetcher.forStreamingTier(AssetStreamingTier.CONSTRAINED, http, scope, cap)
            assertEquals(2, anim.maxConcurrent)
            assertEquals(1, anim.maxPriorityConcurrent)
            assertEquals(4 * 1024 * 1024, anim.maxResponseBytes)

            val sound = SoundFetcher.forStreamingTier(AssetStreamingTier.CONSTRAINED, http, scope, cap)
            assertEquals(2, sound.maxConcurrent)
            assertEquals(2 * 1024 * 1024, sound.maxBytesPerSound)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun meshFetcherDecodeSemaphoreCapsConcurrentDecodesAcrossRequestAndPeekNonBlocking() = runBlocking {
        val asset = twoLodMeshAsset()
        val http = StubHttp(onGet = { _, _ -> HttpResponse(200, asset) })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = MeshFetcher.forStreamingTier(
                tier = AssetStreamingTier.CONSTRAINED,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetMesh2" },
            )
            // Seed raw bytes for 6 distinct meshes so peekNonBlocking() can kick off LOD decodes immediately.
            val seedIds = List(6) { UUID(1L, it.toLong() + 1L) }
            for (id in seedIds) {
                val _ = fetcher.request(id, preferredLod = "high_lod")!!.await().getOrThrow()
            }

            val activeNormal = AtomicInteger(0)
            val peakNormal = AtomicInteger(0)
            val firstNormalEntered = CountDownLatch(1)
            val releaseNormal = CountDownLatch(1)
            val completedNormal = CountDownLatch(6)

            val priorityEntered = CountDownLatch(1)

            fetcher.meshDecoder = { bytes, lod, maxInflated ->
                if (lod == "lowest_lod") {
                    val cur = activeNormal.incrementAndGet()
                    peakNormal.accumulateAndGet(cur, ::maxOf)
                    firstNormalEntered.countDown()
                    assertTrue("Timed out waiting for releaseNormal", releaseNormal.await(5, TimeUnit.SECONDS))
                    try {
                        LlMesh.decode(bytes, lod, maxInflated)
                    } finally {
                        activeNormal.decrementAndGet()
                        completedNormal.countDown()
                    }
                } else {
                    priorityEntered.countDown()
                    LlMesh.decode(bytes, lod, maxInflated)
                }
            }

            // Trigger 3 decodes via peekNonBlocking() and 3 via request() on the normal lane (cap = 1).
            val requestDeferreds = ArrayList<kotlinx.coroutines.Deferred<Result<LlMesh.Decoded>>>()
            for (i in 0 until 3) {
                assertNull(fetcher.peekNonBlocking(seedIds[i], preferredLod = "lowest_lod"))
            }
            for (i in 3 until 6) {
                requestDeferreds += fetcher.request(seedIds[i], preferredLod = "lowest_lod", highPriority = false)!!
            }

            assertTrue("First normal decode must start", firstNormalEntered.await(5, TimeUnit.SECONDS))

            // While normal lane is saturated (1/1), a high-priority decode must still progress via priorityDecodeGate.
            val priorityId = UUID(2L, 99L)
            val priorityDecoded = withTimeout(5_000) {
                fetcher.request(priorityId, preferredLod = "high_lod", highPriority = true)!!.await().getOrThrow()
            }
            assertEquals("high_lod", priorityDecoded.lod)
            assertTrue("Priority decode must run while normal lane is blocked", priorityEntered.await(5, TimeUnit.SECONDS))
            assertEquals("Active normal decodes must never exceed 1 while blocked", 1, activeNormal.get())

            // Release the normal lane and verify all 6 finish with peak concurrency == 1.
            releaseNormal.countDown()
            assertTrue("All 6 normal decodes must complete", completedNormal.await(5, TimeUnit.SECONDS))
            for (d in requestDeferreds) {
                assertEquals("lowest_lod", d.await().getOrThrow().lod)
            }
            assertEquals("Peak normal decode concurrency must not exceed CONSTRAINED cap (1)", 1, peakNormal.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun meshFetcherClearCancelsQueuedDecodesWithoutLeakingPermits() = runBlocking {
        val asset = twoLodMeshAsset()
        val http = StubHttp(onGet = { _, _ -> HttpResponse(200, asset) })
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = MeshFetcher.forStreamingTier(
                tier = AssetStreamingTier.CONSTRAINED,
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetMesh2" },
            )
            val id1 = UUID(3L, 1L)
            val id2 = UUID(3L, 2L)
            val entered = CountDownLatch(1)
            val release = CountDownLatch(1)
            val gateDecode = AtomicInteger(1)

            fetcher.meshDecoder = { bytes, lod, maxInflated ->
                if (gateDecode.getAndSet(0) == 1) {
                    entered.countDown()
                    val _ = release.await(5, TimeUnit.SECONDS)
                }
                LlMesh.decode(bytes, lod, maxInflated)
            }

            val d1 = fetcher.request(id1)!!
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val d2 = fetcher.request(id2)!!

            // Clear while id1 holds the permit and id2 is queued waiting for it.
            fetcher.clear()
            release.countDown()
            withTimeout(5_000) { d2.join() }

            assertTrue("Queued job must be cancelled on clear()", d2.isCancelled)
            assertNull("Cleared mesh must not be retained", fetcher.peek(id1))
            assertNull("Cleared queued mesh must not be retained", fetcher.peek(id2))

            // Verify permit was not leaked: a fresh decode after clear() succeeds immediately.
            val id3 = UUID(3L, 3L)
            val decoded = withTimeout(5_000) { fetcher.request(id3)!!.await().getOrThrow() }
            assertEquals("high_lod", decoded.lod)
            // Avoid unused warning on d1 while letting it finish cleanly.
            val _ = d1.isActive
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun capabilityAssetCacheRespectsMaxPriorityConcurrentOnConstrainedMeshDownloads() = runBlocking {
        val activeTotal = AtomicInteger(0)
        val peakTotal = AtomicInteger(0)
        val activeNormal = AtomicInteger(0)
        val activePriority = AtomicInteger(0)
        val threeEntered = CountDownLatch(3)
        val releaseAll = CompletableDeferred<Unit>()

        val http = StubHttp(
            onGet = { url, _ ->
                val isPriority = url.contains("00000000-0000-0002")
                if (isPriority) activePriority.incrementAndGet() else activeNormal.incrementAndGet()
                val cur = activeTotal.incrementAndGet()
                peakTotal.accumulateAndGet(cur, ::maxOf)
                threeEntered.countDown()
                releaseAll.await()
                activeTotal.decrementAndGet()
                if (isPriority) activePriority.decrementAndGet() else activeNormal.decrementAndGet()
                HttpResponse(200, byteArrayOf(1))
            },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetMesh2" },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = AssetStreamingTier.CONSTRAINED.meshMaxConcurrent,
                maxPriorityConcurrent = AssetStreamingTier.CONSTRAINED.meshMaxPriorityConcurrent,
            ) { it }

            assertEquals(2, cache.maxConcurrent)
            assertEquals(1, cache.maxPriorityConcurrent)

            val normalJobs = (1L..4L).map { cache.request(UUID(1L, it), highPriority = false)!! }
            val priorityJobs = (1L..3L).map { cache.request(UUID(2L, it), highPriority = true)!! }

            assertTrue("Expected 2 normal + 1 priority reads to enter concurrently", threeEntered.await(5, TimeUnit.SECONDS))
            assertEquals(2, activeNormal.get())
            assertEquals(1, activePriority.get())
            assertEquals(3, activeTotal.get())

            releaseAll.complete(Unit)
            for (job in normalJobs + priorityJobs) {
                assertTrue(job.await().isSuccess)
            }
            assertEquals("CONSTRAINED downloads must never exceed 3 concurrent reads (2 normal + 1 priority)", 3, peakTotal.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun llMeshDecodeAndMeshFetcherEnforceMaxInflatedBytesAndMaxResponseBytes() = runBlocking {
        val asset = twoLodMeshAsset()
        // Inflated submesh block is several hundred bytes; a 64-byte cap must reject it.
        var threw = false
        try {
            val _ = LlMesh.decode(asset, preferred = "high_lod", maxInflatedBytes = 64)
        } catch (e: IllegalArgumentException) {
            threw = e.message?.contains("too large") == true
        }
        assertTrue("LlMesh.decode must reject blocks exceeding maxInflatedBytes", threw)

        val recordedMaxResponseBytes = CopyOnWriteArrayList<Int>()
        val http = StubHttp(
            onGet = { _, maxResponseBytes ->
                recordedMaxResponseBytes += maxResponseBytes
                HttpResponse(200, asset)
            },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // Tight maxInflatedBytes fails decode in MeshFetcher.
            val inflatedCapped = MeshFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetMesh2" },
                maxResponseBytes = 16 * 1024 * 1024,
                maxInflatedBytes = 64,
            )
            val inflatedResult = inflatedCapped.request(UUID(4L, 1L))!!.await()
            assertTrue(inflatedResult.isFailure)
            assertEquals(16 * 1024 * 1024, recordedMaxResponseBytes.single())

            // Oversized response above maxResponseBytes is rejected before decode.
            val responseCapped = MeshFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetMesh2" },
                maxResponseBytes = asset.size - 1,
            )
            val responseResult = responseCapped.request(UUID(4L, 2L))!!.await()
            assertTrue(responseResult.isFailure)
            assertTrue(responseResult.exceptionOrNull() is IOException)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sculptFetcherEnforcesMaxSourcePixelsAndMaxResponseBytes() = runBlocking {
        val oversizedHeader = minimalSizCodestream(width = 4096, height = 2048) // 8 MP > 4 MP CONSTRAINED cap
        val validSmallSculpt = J2kEncoder.encodeCodestream(ByteArray(32 * 32 * 3), 32, 32, components = 3)
        val idOversizedPixels = UUID(5L, 1L)
        val idValid = UUID(5L, 2L)
        val idOversizedResponse = UUID(5L, 3L)
        val recordedMaxResponseBytes = CopyOnWriteArrayList<Int>()

        val http = StubHttp(
            onGet = { url, maxResponseBytes ->
                recordedMaxResponseBytes += maxResponseBytes
                when {
                    idOversizedPixels.toString() in url -> HttpResponse(200, oversizedHeader)
                    idValid.toString() in url -> HttpResponse(200, validSmallSculpt)
                    idOversizedResponse.toString() in url -> HttpResponse(200, validSmallSculpt)
                    else -> HttpResponse(404, ByteArray(0))
                }
            },
        )
        val constrainedScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tightResponseScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val constrained = SculptFetcher.forStreamingTier(
                tier = AssetStreamingTier.CONSTRAINED,
                http = http,
                scope = constrainedScope,
                capability = { "https://sim.example/GetTexture" },
            )
            assertTrue(constrained.request(idOversizedPixels))
            assertTrue(constrained.request(idValid))
            withTimeout(5_000) {
                for (child in constrainedScope.coroutineContext[kotlinx.coroutines.Job]!!.children.toList()) {
                    child.join()
                }
            }

            assertNull("8 MP sculpt codestream must fail under CONSTRAINED 4 MP cap", constrained.peek(idOversizedPixels))
            assertTrue(
                "Failure must be J2kException from maxSourcePixels cap (was ${constrained.failure(idOversizedPixels)})",
                constrained.failure(idOversizedPixels) is J2kException,
            )
            assertNotNull("Valid 32x32 sculpt map must decode under CONSTRAINED tier", constrained.peek(idValid))
            assertTrue(
                "CONSTRAINED SculptFetcher must pass 16 MiB maxResponseBytes to Http.get",
                recordedMaxResponseBytes.all { it == 16 * 1024 * 1024 },
            )

            // Verify responses exceeding maxResponseBytes are rejected before decode.
            val tightCapSculpt = SculptFetcher(
                http = http,
                scope = tightResponseScope,
                capability = { "https://sim.example/GetTexture" },
                maxConcurrent = 1,
                maxResponseBytes = validSmallSculpt.size - 1,
                maxSourcePixels = J2kDecoder.CONSTRAINED_MAX_SOURCE_PIXELS,
            )
            assertTrue(tightCapSculpt.request(idOversizedResponse))
            withTimeout(5_000) {
                for (child in tightResponseScope.coroutineContext[kotlinx.coroutines.Job]!!.children.toList()) {
                    child.join()
                }
            }
            assertNull("Oversized sculpt response must be rejected", tightCapSculpt.peek(idOversizedResponse))
            assertTrue(
                "Oversized sculpt response must report IOException",
                tightCapSculpt.failure(idOversizedResponse) is IOException,
            )
        } finally {
            constrainedScope.cancel()
            tightResponseScope.cancel()
        }
    }

    @Test
    fun updateTierLimitsDowngradesAllSixFetchersWithoutDeadlockingActiveRequests() = runBlocking {
        val activeMeshDownloads = AtomicInteger(0)
        val peakMeshDownloads = AtomicInteger(0)
        val startedInitial = CountDownLatch(3)
        val releaseInitial = CompletableDeferred<Unit>()
        val startedAfterDowngrade = CountDownLatch(2)
        val releaseAfterDowngrade = CompletableDeferred<Unit>()
        val meshBytes = twoLodMeshAsset()
        val initialIds = List(3) { UUID.randomUUID() }.toSet()
        val postDowngradeIds = List(4) { UUID.randomUUID() }
        val recordedMaxBytes = CopyOnWriteArrayList<Int>()

        val http = StubHttp(
            onGet = { url, maxResponseBytes ->
                recordedMaxBytes += maxResponseBytes
                val inFlight = activeMeshDownloads.incrementAndGet()
                peakMeshDownloads.accumulateAndGet(inFlight, ::maxOf)
                try {
                    val isInitial = initialIds.any { it.toString() in url }
                    if (isInitial) {
                        startedInitial.countDown()
                        releaseInitial.await()
                    } else {
                        startedAfterDowngrade.countDown()
                        releaseAfterDowngrade.await()
                    }
                    HttpResponse(200, meshBytes)
                } finally {
                    activeMeshDownloads.decrementAndGet()
                }
            },
        )

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cap = { "https://sim.example/cap" }
            val mesh = MeshFetcher.forStreamingTier(AssetStreamingTier.STANDARD, http, scope, cap)
            val sculpt = SculptFetcher.forStreamingTier(AssetStreamingTier.STANDARD, http, scope, cap)
            val material = MaterialFetcher.forStreamingTier(AssetStreamingTier.STANDARD, http, scope, cap)
            val legacy = LegacyMaterialFetcher.forStreamingTier(AssetStreamingTier.STANDARD, http, scope, cap)
            val anim = AnimFetcher.forStreamingTier(AssetStreamingTier.STANDARD, http, scope, cap)
            val sound = SoundFetcher.forStreamingTier(AssetStreamingTier.STANDARD, http, scope, cap)

            // Start 3 concurrent normal mesh downloads under STANDARD (6 permits).
            val initialJobs = initialIds.map { id -> mesh.request(id)!! }
            assertTrue("initial 3 mesh downloads must enter http.get", startedInitial.await(5, TimeUnit.SECONDS))

            // Downgrade all six fetchers while requests are actively in flight.
            mesh.updateTierLimits(AssetStreamingTier.CONSTRAINED)
            sculpt.updateTierLimits(AssetStreamingTier.CONSTRAINED)
            material.updateTierLimits(AssetStreamingTier.CONSTRAINED)
            legacy.updateTierLimits(AssetStreamingTier.CONSTRAINED)
            anim.updateTierLimits(AssetStreamingTier.CONSTRAINED)
            sound.updateTierLimits(AssetStreamingTier.CONSTRAINED)

            assertEquals(AssetStreamingTier.CONSTRAINED.meshMaxConcurrent, mesh.maxConcurrent)
            assertEquals(AssetStreamingTier.CONSTRAINED.meshMaxPriorityConcurrent, mesh.maxPriorityConcurrent)
            assertEquals(AssetStreamingTier.CONSTRAINED.meshMaxDecodeConcurrent, mesh.maxDecodeConcurrent)
            assertEquals(AssetStreamingTier.CONSTRAINED.meshMaxPriorityDecodeConcurrent, mesh.maxPriorityDecodeConcurrent)
            assertEquals(AssetStreamingTier.CONSTRAINED.meshMaxResponseBytes, mesh.maxResponseBytes)
            assertEquals(AssetStreamingTier.CONSTRAINED.meshMaxInflatedBytes, mesh.maxInflatedBytes)

            assertEquals(AssetStreamingTier.CONSTRAINED.sculptMaxConcurrent, sculpt.maxConcurrent)
            assertEquals(AssetStreamingTier.CONSTRAINED.sculptMaxPriorityConcurrent, sculpt.maxPriorityConcurrent)
            assertEquals(AssetStreamingTier.CONSTRAINED.sculptMaxResponseBytes, sculpt.maxResponseBytes)
            assertEquals(AssetStreamingTier.CONSTRAINED.sculptMaxSourcePixels, sculpt.maxSourcePixels)

            assertEquals(AssetStreamingTier.CONSTRAINED.materialMaxConcurrent, material.maxConcurrent)
            assertEquals(AssetStreamingTier.CONSTRAINED.materialMaxPriorityConcurrent, material.maxPriorityConcurrent)
            assertEquals(AssetStreamingTier.CONSTRAINED.materialMaxResponseBytes, material.maxResponseBytes)

            assertEquals(AssetStreamingTier.CONSTRAINED.legacyMaterialMaxConcurrent, legacy.maxConcurrent)
            assertEquals(AssetStreamingTier.CONSTRAINED.legacyMaterialMaxBatchSize, legacy.maxBatchSize)
            assertEquals(AssetStreamingTier.CONSTRAINED.legacyMaterialMaxResponseBytes, legacy.maxResponseBytes)

            assertEquals(AssetStreamingTier.CONSTRAINED.animMaxConcurrent, anim.maxConcurrent)
            assertEquals(AssetStreamingTier.CONSTRAINED.animMaxPriorityConcurrent, anim.maxPriorityConcurrent)
            assertEquals(AssetStreamingTier.CONSTRAINED.animMaxResponseBytes, anim.maxResponseBytes)

            assertEquals(AssetStreamingTier.CONSTRAINED.soundMaxConcurrent, sound.maxConcurrent)
            assertEquals(AssetStreamingTier.CONSTRAINED.soundMaxBytesPerSound, sound.maxBytesPerSound)

            // In-flight requests must finish cleanly without cancellation or deadlock.
            releaseInitial.complete(Unit)
            for (job in initialJobs) {
                assertTrue("in-flight mesh download must succeed after downgrade", withTimeout(5_000) { job.await() }.isSuccess)
            }

            // Subsequent downloads must respect the lowered CONSTRAINED concurrency cap (2) and 16 MiB response cap.
            peakMeshDownloads.set(0)
            recordedMaxBytes.clear()
            val postJobs = postDowngradeIds.map { id -> mesh.request(id)!! }
            assertTrue("2 post-downgrade mesh downloads must enter http.get", startedAfterDowngrade.await(5, TimeUnit.SECONDS))
            assertEquals("CONSTRAINED cap must bound active downloads to 2", 2, activeMeshDownloads.get())
            releaseAfterDowngrade.complete(Unit)
            for (job in postJobs) {
                assertTrue("post-downgrade mesh download must succeed", withTimeout(5_000) { job.await() }.isSuccess)
            }
            assertTrue("Peak concurrency after downgrade must stay <= 2 (was ${peakMeshDownloads.get()})", peakMeshDownloads.get() <= 2)
            assertTrue(
                "Post-downgrade mesh requests must pass 16 MiB maxResponseBytes",
                recordedMaxBytes.isNotEmpty() && recordedMaxBytes.all { it == AssetStreamingTier.CONSTRAINED.meshMaxResponseBytes },
            )

            // Upgrading back to STANDARD restores full limits.
            mesh.updateTierLimits(AssetStreamingTier.STANDARD)
            assertEquals(AssetStreamingTier.STANDARD.meshMaxConcurrent, mesh.maxConcurrent)
            assertEquals(AssetStreamingTier.STANDARD.meshMaxInflatedBytes, mesh.maxInflatedBytes)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun updateCacheLimitsEvictsOldestEntriesAcrossLegacyMaterialsAnimationsAndSounds() = runBlocking {
        val animBytes = AnimDecoder.encode(
            KeyframeAnim(
                version = 1,
                subVersion = 0,
                basePriority = 3,
                duration = 1.0f,
                emoteName = "",
                loopInPoint = 0f,
                loopOutPoint = 1.0f,
                loop = false,
                easeInDuration = 0.1f,
                easeOutDuration = 0.1f,
                handPose = 0,
                joints = emptyList(),
            ),
        )
        // Minimal valid Ogg Vorbis identification header + eos page for OggInfo.parse.
        val oggPage = buildMinimalOggVorbisBytes()
        val legacyResponse = "<llsd><array></array></llsd>".toByteArray(Charsets.UTF_8)

        val http = StubHttp(
            onGet = { url, _ ->
                when {
                    "animation_id=" in url -> HttpResponse(200, animBytes)
                    "sound_id=" in url -> HttpResponse(200, oggPage)
                    else -> HttpResponse(404, ByteArray(0))
                }
            },
            onPost = { _, _ -> HttpResponse(200, legacyResponse) },
        )

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cap = { "https://sim.example/cap" }
            val legacy = LegacyMaterialFetcher(http, scope, cap, maxEntries = 10, batchDelayMs = 0L)
            val legacyIds = List(4) { UUID.randomUUID() }
            for (id in legacyIds) legacy.request(id)
            withTimeout(5_000) {
                while (legacy.cachedCount < 4) {
                    kotlinx.coroutines.yield()
                }
            }
            assertEquals(4, legacy.cachedCount)
            legacy.updateCacheLimits(maxEntries = 2)
            assertEquals(2, legacy.maxEntries)
            assertEquals(2, legacy.cachedCount)

            val anim = AnimFetcher(http, scope, cap, maxCachedBytes = 1024L * 1024L)
            val animIds = List(3) { UUID.randomUUID() }
            for (id in animIds) {
                assertTrue(withTimeout(5_000) { anim.request(id)!!.await() }.isSuccess)
            }
            assertNotNull(anim.peek(animIds[0]))
            anim.updateCacheLimits(maxCachedBytes = 1L)
            assertEquals(1L, anim.maxCachedBytes)
            assertNull("Evicted animation must no longer be cached", anim.peek(animIds[0]))

            val sound = SoundFetcher(http, scope, cap, maxCacheBytes = 1024L * 1024L)
            val soundIds = List(3) { UUID.randomUUID() }
            for (id in soundIds) {
                assertTrue(withTimeout(5_000) { sound.fetch(id) }.isSuccess)
            }
            assertNotNull(sound.peek(soundIds[0]))
            sound.updateCacheLimits(maxCacheBytes = 1L)
            assertEquals(1L, sound.maxCacheBytes)
            assertNull("Evicted sound must no longer be cached", sound.peek(soundIds[0]))
        } finally {
            scope.cancel()
        }
    }

    private fun buildMinimalOggVorbisBytes(): ByteArray {
        val vorbisId = ByteArray(30)
        vorbisId[0] = 1
        "vorbis".toByteArray(Charsets.US_ASCII).copyInto(vorbisId, 1)
        // channels = 1 at offset 11, sampleRate = 44100 (LE) at offset 12..15
        vorbisId[11] = 1
        vorbisId[12] = (44100 and 0xFF).toByte()
        vorbisId[13] = ((44100 ushr 8) and 0xFF).toByte()
        vorbisId[14] = ((44100 ushr 16) and 0xFF).toByte()
        vorbisId[15] = ((44100 ushr 24) and 0xFF).toByte()
        val page = ByteArray(27 + 1 + vorbisId.size)
        "OggS".toByteArray(Charsets.US_ASCII).copyInto(page, 0)
        page[4] = 0 // version
        page[5] = 0x06 // BOS | EOS
        // granulePos = 44100 (1 second) at offset 6..13
        page[6] = (44100 and 0xFF).toByte()
        page[7] = ((44100 ushr 8) and 0xFF).toByte()
        page[26] = 1 // 1 segment
        page[27] = vorbisId.size.toByte()
        vorbisId.copyInto(page, 28)
        return page
    }
}
