package app.linkpoint.core

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.image.J2kDecoder
import app.linkpoint.core.image.J2kEncoder
import app.linkpoint.core.image.J2kHeader
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.net.CapabilityAssetCache
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.capabilityAssetUrl
import app.linkpoint.core.scene.AnimDecoder
import app.linkpoint.core.scene.AnimFetcher
import app.linkpoint.core.scene.KeyframeAnim
import app.linkpoint.core.scene.Sculpt
import app.linkpoint.core.scene.SculptFetcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

class CapabilityAssetCacheTest {
    private data class RecordedGet(
        val url: String,
        val headers: Map<String, String>,
        val timeoutMs: Int,
    )

    private class RecordingHttp(
        private val handler: suspend (RecordedGet) -> HttpResponse,
    ) : Http {
        val gets = CopyOnWriteArrayList<RecordedGet>()

        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse {
            val req = RecordedGet(url, headers, timeoutMs)
            gets += req
            return handler(req)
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

    // Completion-driven texture waits, same pattern as TextureCompressionTest /
    // TextureFetcherConcurrencyTest: observeFullAsync fires onReady/onFailed from the
    // cache Deferred's invokeOnCompletion, so the wakeup is decode completion itself,
    // not a peek/delay poll. Request acceptance is still asserted at each call site
    // before joining via observe; the withTimeout in awaitObserved is only the same
    // 5_000ms deadlock guard the polls used, now carrying fetcher.failure(id) so a
    // decode failure is distinguishable from a hang.
    private fun observeFullDeferred(
        fetcher: TextureFetcher,
        id: UUID,
        label: String,
        highPriority: Boolean = false,
    ): CompletableDeferred<Unit> {
        val done = CompletableDeferred<Unit>()
        assertTrue(
            "$label: observeFullAsync must join the request for $id",
            fetcher.observeFullAsync(
                id = id,
                highPriority = highPriority,
                onReady = { val _ = done.complete(Unit) },
                onFailed = {
                    val _ = done.completeExceptionally(
                        AssertionError("$label failed for $id (failure=${fetcher.failure(id)})", it),
                    )
                },
            ),
        )
        return done
    }

    private fun observeFullFailureDeferred(
        fetcher: TextureFetcher,
        id: UUID,
        label: String,
    ): CompletableDeferred<Unit> {
        val done = CompletableDeferred<Unit>()
        assertTrue(
            "$label: observeFullAsync must join the request for $id",
            fetcher.observeFullAsync(
                id = id,
                onReady = {
                    val _ = done.completeExceptionally(
                        AssertionError("$label unexpectedly decoded for $id"),
                    )
                },
                onFailed = { val _ = done.complete(Unit) },
            ),
        )
        return done
    }

    private suspend fun CompletableDeferred<Unit>.awaitObserved(
        fetcher: TextureFetcher,
        id: UUID,
        label: String,
    ) {
        try {
            withTimeout(5_000L) { await() }
        } catch (e: TimeoutCancellationException) {
            throw AssertionError("$label did not complete for $id (failure=${fetcher.failure(id)})", e)
        }
    }

    @Test
    fun raceDeduplicatesDownloadAndCancelsLosingJob() = runBlocking {
        val id = UUID.randomUUID()
        val capBarrier = CountDownLatch(2)
        val enteredHttp = CompletableDeferred<Unit>()
        val releaseHttp = CompletableDeferred<Unit>()
        val httpCalls = AtomicInteger(0)

        val http = RecordingHttp {
            httpCalls.incrementAndGet()
            enteredHttp.complete(Unit)
            releaseHttp.await()
            HttpResponse(200, "mesh-bytes".toByteArray(Charsets.UTF_8))
        }

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = {
                    capBarrier.countDown()
                    assertTrue("both callers must reach capability()", capBarrier.await(5, TimeUnit.SECONDS))
                    "https://sim.example/cap/GetMesh2"
                },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 4,
            ) { bytes -> bytes.toString(Charsets.UTF_8) }

            val caller1 = async(Dispatchers.IO) { cache.request(id)!! }
            val caller2 = async(Dispatchers.IO) { cache.request(id)!! }

            val d1 = caller1.await()
            val d2 = caller2.await()
            assertSame("losing putIfAbsent caller must join the winning Deferred", d1, d2)

            withTimeout(5_000) { enteredHttp.await() }
            assertEquals("only the winning job may perform the HTTP download", 1, httpCalls.get())
            assertEquals(1, cache.pending)
            assertEquals(
                "losing race job must be cancelled and detached from parent scope",
                1,
                scope.coroutineContext[Job]!!.children.count(),
            )

            releaseHttp.complete(Unit)
            assertEquals("mesh-bytes", d1.await().getOrThrow())
            assertEquals("mesh-bytes", cache.peek(id))
            assertEquals(0, cache.pending)
            assertEquals(1, httpCalls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun querySeparatorSelectsQuestionMarkOrAmpersandFromCapabilityUrl() = runBlocking {
        val idPlain = UUID.fromString("11111111-1111-1111-1111-111111111111")
        val idWithQuery = UUID.fromString("22222222-2222-2222-2222-222222222222")

        assertEquals(
            "https://sim.example/cap/GetMesh2?mesh_id=$idPlain",
            capabilityAssetUrl("https://sim.example/cap/GetMesh2", "mesh_id", idPlain),
        )
        assertEquals(
            "https://sim.example/cap/GetMesh2?region=main&mesh_id=$idWithQuery",
            capabilityAssetUrl("https://sim.example/cap/GetMesh2?region=main", "mesh_id", idWithQuery),
        )

        var activeCap = "https://sim.example/cap/ViewerAsset"
        val http = RecordingHttp { HttpResponse(200, byteArrayOf(42)) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { activeCap },
                queryParam = "material_id",
                label = "Material",
            ) { it.single().toInt() }

            assertEquals(42, cache.request(idPlain)!!.await().getOrThrow())
            activeCap = "https://sim.example/cap/ViewerAsset?region_id=abc"
            assertEquals(42, cache.request(idWithQuery)!!.await().getOrThrow())

            assertEquals(
                listOf(
                    "https://sim.example/cap/ViewerAsset?material_id=$idPlain",
                    "https://sim.example/cap/ViewerAsset?region_id=abc&material_id=$idWithQuery",
                ),
                http.gets.map { it.url },
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun animFetcherDownloadsWith30SecondTimeoutAndCachesResultsAndFailures() = runBlocking {
        val animId = UUID.randomUUID()
        val failedId = UUID.randomUUID()
        val animBytes = AnimDecoder.encode(
            KeyframeAnim(
                version = 1,
                subVersion = 0,
                basePriority = 4,
                duration = 1.5f,
                emoteName = "",
                loopInPoint = 0f,
                loopOutPoint = 1.5f,
                loop = true,
                easeInDuration = 0.2f,
                easeOutDuration = 0.2f,
                handPose = 1,
                joints = emptyList(),
            ),
        )

        val http = RecordingHttp { req ->
            if (animId.toString() in req.url) {
                HttpResponse(200, animBytes)
            } else {
                HttpResponse(503, ByteArray(0))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = AnimFetcher(http, scope, { "https://sim.example/ViewerAsset?cap=1" })

            val first = fetcher.request(animId)!!
            val decoded = first.await().getOrThrow()
            assertEquals(1.5f, decoded.duration, 1e-4f)
            assertEquals(4, decoded.basePriority)
            assertSame(decoded, fetcher.peek(animId))
            assertSame(first, fetcher.request(animId))

            val recorded = http.gets.single()
            assertEquals("https://sim.example/ViewerAsset?cap=1&animation_id=$animId", recorded.url)
            assertTrue(recorded.headers.isEmpty())
            assertEquals(30_000, recorded.timeoutMs)

            val failed = fetcher.request(failedId)!!.await()
            assertTrue(failed.isFailure)
            assertNull(fetcher.peek(failedId))
            assertTrue(fetcher.failure(failedId)?.message?.contains("HTTP 503") == true)

            fetcher.clear()
            assertNull(fetcher.peek(animId))
            assertNull(fetcher.failure(failedId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun animFetcherEnforcesByteLruEvictionAndRefreshesRecencyOnPeek() = runBlocking {
        val id1 = UUID.randomUUID()
        val id2 = UUID.randomUUID()
        val id3 = UUID.randomUUID()
        val sampleAnim = KeyframeAnim(
            version = 1,
            subVersion = 0,
            basePriority = 3,
            duration = 2.0f,
            emoteName = "smile",
            loopInPoint = 0f,
            loopOutPoint = 2.0f,
            loop = true,
            easeInDuration = 0.25f,
            easeOutDuration = 0.25f,
            handPose = 0,
            joints = listOf(
                KeyframeAnim.JointTrack(
                    name = "mTorso",
                    priority = 3,
                    rotations = List(16) { i ->
                        KeyframeAnim.RotKey(i * 0.1f, app.linkpoint.core.scene.Quat.IDENTITY)
                    },
                    positions = List(8) { i ->
                        KeyframeAnim.PosKey(i * 0.2f, app.linkpoint.core.scene.Vec3(0f, 0f, 0f))
                    },
                ),
            ),
        )
        val encoded = AnimDecoder.encode(sampleAnim)
        val decodedSample = AnimDecoder.decode(encoded)
        val singleAnimBytes = AnimFetcher.estimateAnimBytes(decodedSample)
        assertTrue("estimateAnimBytes must be positive", singleAnimBytes > 0L)

        val http = RecordingHttp { HttpResponse(200, encoded) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // Budget holds two animations, so loading a third evicts the least-recently-used entry.
            val fetcher = AnimFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example/ViewerAsset" },
                maxCachedBytes = singleAnimBytes * 2L,
            )

            assertNotNull(fetcher.request(id1)!!.await().getOrThrow())
            assertNotNull(fetcher.request(id2)!!.await().getOrThrow())
            // Refresh id1 so id2 becomes the LRU victim.
            assertNotNull(fetcher.peek(id1))

            assertNotNull(fetcher.request(id3)!!.await().getOrThrow())
            assertNotNull("Most-recently-peeked animation must stay cached", fetcher.peek(id1))
            assertNull("Least-recently-used animation must be evicted when maxCachedBytes is exceeded", fetcher.peek(id2))
            assertNotNull("Newly decoded animation must stay cached", fetcher.peek(id3))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun animFetcherTrimMemoryDropsCompletedAnimationsButPreservesFailures() = runBlocking {
        val goodId = UUID.randomUUID()
        val badId = UUID.randomUUID()
        val animBytes = AnimDecoder.encode(
            KeyframeAnim(
                version = 1,
                subVersion = 0,
                basePriority = 2,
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
        val http = RecordingHttp { req ->
            if (goodId.toString() in req.url) {
                HttpResponse(200, animBytes)
            } else {
                HttpResponse(500, ByteArray(0))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = AnimFetcher(http, scope, { "https://sim.example/ViewerAsset" })
            assertNotNull(fetcher.request(goodId)!!.await().getOrThrow())
            assertTrue(fetcher.request(badId)!!.await().isFailure)

            assertNotNull(fetcher.peek(goodId))
            assertNotNull(fetcher.failure(badId))

            fetcher.trimMemory()
            assertNull("trimMemory must drop completed animations from heap", fetcher.peek(goodId))
            assertNotNull("trimMemory must preserve cached failure entries", fetcher.failure(badId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sculptFetcherDownscales128PxMapTo64PxUsingSharedJ2kDiscardHelper() = runBlocking {
        val checker128 = javaClass.getResourceAsStream("/mock/checker.j2k")!!.readBytes()
        assertEquals(128 to 128, J2kHeader.size(checker128))
        assertEquals(0, J2kHeader.discardLevelsFor(checker128, 128))
        assertEquals(1, J2kHeader.discardLevelsFor(checker128, 64))
        assertEquals(2, J2kHeader.discardLevelsFor(checker128, 32))
        assertEquals(0, J2kHeader.discardLevelsFor(byteArrayOf(1, 2, 3), 64))

        val sculptId = UUID.randomUUID()
        val http = RecordingHttp { HttpResponse(200, checker128) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = SculptFetcher(http, scope, { "https://sim.example/GetTexture" })
            assertTrue(fetcher.request(sculptId))

            // SculptFetcher exposes no completion flow; its download/decode job is a
            // child of this dedicated scope, so awaitIdle joins it exactly (same
            // 5_000ms guard the poll used) instead of polling peek.
            scope.awaitIdle(timeoutMs = 5_000L, what = "sculpt map fetch for $sculptId")
            assertNull(
                "sculpt map fetch must not fail (failure=${fetcher.failure(sculptId)})",
                fetcher.failure(sculptId),
            )

            val img = fetcher.peek(sculptId)!!
            assertEquals(64, img.width)
            assertEquals(64, img.height)

            val recorded = http.gets.single()
            assertEquals("https://sim.example/GetTexture?texture_id=$sculptId", recorded.url)
            assertEquals(mapOf("Accept" to "image/x-j2c"), recorded.headers)
            assertEquals(60_000, recorded.timeoutMs)
        } finally {
            scope.cancel()
        }
    }

    private fun gradientSculptJ2k(width: Int, height: Int, levels: Int): ByteArray {
        val pixels = ByteArray(width * height * 3)
        for (y in 0 until height) {
            val g = if (height > 1) (y * 255) / (height - 1) else 128
            for (x in 0 until width) {
                val r = if (width > 1) (x * 255) / (width - 1) else 128
                val b = ((r + g) / 2) and 0xFF
                val o = (y * width + x) * 3
                pixels[o] = r.toByte()
                pixels[o + 1] = g.toByte()
                pixels[o + 2] = b.toByte()
            }
        }
        return J2kEncoder.encodeCodestream(pixels, width, height, components = 3, levels = levels)
    }

    @Test
    fun sculptFetcherDownsamplesLowDecompositionSquareAndNonSquareMapsAndBuildsValidGeometry() = runBlocking {
        val squareDwt0 = gradientSculptJ2k(width = 1024, height = 1024, levels = 0)
        val squareDwt1 = gradientSculptJ2k(width = 1024, height = 1024, levels = 1)
        val wideDwt0 = gradientSculptJ2k(width = 512, height = 128, levels = 0)
        val tallDwt1 = gradientSculptJ2k(width = 128, height = 512, levels = 1)

        assertEquals(0, J2kHeader.decompositionLevels(squareDwt0))
        assertEquals(1, J2kHeader.decompositionLevels(squareDwt1))
        assertEquals(0, J2kHeader.decompositionLevels(wideDwt0))
        assertEquals(1, J2kHeader.decompositionLevels(tallDwt1))

        // Confirm raw J2K decode with discardLevelsFor(..., 64) still returns oversized images.
        assertEquals(
            1024,
            J2kDecoder.decode(squareDwt0, discardLevels = J2kHeader.discardLevelsFor(squareDwt0, 64)).width,
        )
        assertEquals(
            512,
            J2kDecoder.decode(squareDwt1, discardLevels = J2kHeader.discardLevelsFor(squareDwt1, 64)).width,
        )
        assertEquals(
            512,
            J2kDecoder.decode(wideDwt0, discardLevels = J2kHeader.discardLevelsFor(wideDwt0, 64)).width,
        )
        assertEquals(
            256,
            J2kDecoder.decode(tallDwt1, discardLevels = J2kHeader.discardLevelsFor(tallDwt1, 64)).height,
        )

        val idSquare0 = UUID.randomUUID()
        val idSquare1 = UUID.randomUUID()
        val idWide0 = UUID.randomUUID()
        val idTall1 = UUID.randomUUID()
        val payloads = mapOf(
            idSquare0 to squareDwt0,
            idSquare1 to squareDwt1,
            idWide0 to wideDwt0,
            idTall1 to tallDwt1,
        )
        val http = RecordingHttp { req ->
            val body = payloads.entries.first { (id, _) -> id.toString() in req.url }.value
            HttpResponse(200, body)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = SculptFetcher(http, scope, { "https://sim.example/GetTexture" }, maxDimension = 64)
            for (id in payloads.keys) {
                assertTrue(fetcher.request(id))
            }
            scope.awaitIdle(timeoutMs = 10_000L, what = "low-decomposition sculpt map fetches")

            val expectedDims = mapOf(
                idSquare0 to (64 to 64),
                idSquare1 to (64 to 64),
                idWide0 to (64 to 16),
                idTall1 to (16 to 64),
            )
            for ((id, dims) in expectedDims) {
                assertNull("sculpt fetch must not fail for $id (failure=${fetcher.failure(id)})", fetcher.failure(id))
                val img = fetcher.peek(id)
                assertNotNull("sculpt map must be cached for $id", img)
                val cached = img!!
                assertTrue("width must be <= 64, got ${cached.width}", cached.width <= 64)
                assertTrue("height must be <= 64, got ${cached.height}", cached.height <= 64)
                assertEquals(dims.first, cached.width)
                assertEquals(dims.second, cached.height)
                assertEquals(dims.first * dims.second * 3, cached.data.size)

                val mesh = Sculpt.build(cached, sculptType = 1)
                val vertexCount = mesh.positions.size / 3
                assertTrue("sculpt mesh must have vertices for $id", vertexCount > 0)
                assertTrue("sculpt mesh must have triangles for $id", mesh.indices.isNotEmpty() && mesh.indices.size % 3 == 0)
                assertEquals(mesh.positions.size, mesh.normals.size)
                assertTrue("all sculpt positions must be finite for $id", mesh.positions.all { it.isFinite() })
                assertTrue("all sculpt normals must be finite for $id", mesh.normals.all { it.isFinite() })
                assertTrue("all sculpt indices must be in bounds for $id", mesh.indices.all { it in 0 until vertexCount })
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sculptFetcherKeepsMultipleLowDecompositionMapsCachedUnderSmallByteBudget() = runBlocking {
        val mapDwt0 = gradientSculptJ2k(width = 1024, height = 1024, levels = 0)
        val mapDwt1 = gradientSculptJ2k(width = 1024, height = 1024, levels = 1)
        val ids = List(4) { UUID.randomUUID() }
        val http = RecordingHttp { req ->
            val index = ids.indexOfFirst { it.toString() in req.url }
            HttpResponse(200, if (index % 2 == 0) mapDwt0 else mapDwt1)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            // Four 64x64 RGB maps occupy 4 * 12,288 = 49,152 bytes (< 64 KiB).
            // Without post-decode downsampling, a single 1024x1024 RGB map takes 3 MiB and evicts everything else.
            val fetcher = SculptFetcher(
                http = http,
                scope = scope,
                capability = { "https://sim.example/GetTexture" },
                maxDimension = 64,
                maxCachedBytes = 64L * 1024L,
            )
            for (id in ids) {
                assertTrue(fetcher.request(id))
            }
            scope.awaitIdle(timeoutMs = 10_000L, what = "low-decomposition sculpt cache budget fetches")

            for (id in ids) {
                assertNull("sculpt fetch must not fail for $id (failure=${fetcher.failure(id)})", fetcher.failure(id))
                val img = fetcher.peek(id)
                assertNotNull("all four downsampled sculpt maps must stay cached together under 64 KiB budget", img)
                assertEquals(64, img!!.width)
                assertEquals(64, img.height)
                assertEquals(64 * 64 * 3, img.data.size)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun textureFetcherReleaseDropsCompletedPixelsButKeepsFailures() = runBlocking {
        val checker128 = javaClass.getResourceAsStream("/mock/checker.j2k")!!.readBytes()
        val goodId = UUID.randomUUID()
        val badId = UUID.randomUUID()
        val http = RecordingHttp { req ->
            if (goodId.toString() in req.url) {
                HttpResponse(200, checker128)
            } else {
                HttpResponse(404, ByteArray(0))
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(http, scope, { "https://sim.example/GetTexture" })
            assertTrue(fetcher.request(goodId))
            assertTrue(fetcher.request(badId))

            val goodDone = observeFullDeferred(fetcher, goodId, "good texture fetch")
            val badDone = observeFullFailureDeferred(fetcher, badId, "bad texture fetch")
            goodDone.awaitObserved(fetcher, goodId, "good texture fetch")
            badDone.awaitObserved(fetcher, badId, "bad texture fetch")

            assertNotNull(fetcher.peek(goodId))
            fetcher.release(goodId)
            assertNull("released texture pixels must be dropped from session heap", fetcher.peek(goodId))

            fetcher.release(badId)
            assertNotNull("failed texture entry must be retained after release", fetcher.failure(badId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun textureFetcherRequestAvatarProgressivePromotesToFullTexture() = runBlocking {
        val checker128 = javaClass.getResourceAsStream("/mock/checker.j2k")!!.readBytes()
        val texId = UUID.randomUUID()
        val http = RecordingHttp { HttpResponse(200, checker128) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(http, scope, { "https://sim.example/GetTexture" })
            assertTrue(fetcher.requestAvatarProgressive(texId))
            observeFullDeferred(fetcher, texId, "avatar progressive texture fetch", highPriority = true)
                .awaitObserved(fetcher, texId, "avatar progressive texture fetch")
            val full = fetcher.peek(texId)!!
            assertEquals(128, full.width)
            assertEquals(128, full.height)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun updateMaxCachedBytesEvictsOldestCompletedEntriesWhilePreservingInFlightRequests() = runBlocking {
        val id1 = UUID.randomUUID()
        val id2 = UUID.randomUUID()
        val id3 = UUID.randomUUID()
        val id4 = UUID.randomUUID()
        val inFlightId = UUID.randomUUID()
        val enteredInFlight = CompletableDeferred<Unit>()
        val releaseInFlight = CompletableDeferred<Unit>()
        val payload = ByteArray(100) { 7 }

        val http = RecordingHttp { req ->
            if (inFlightId.toString() in req.url) {
                enteredInFlight.complete(Unit)
                releaseInFlight.await()
            }
            HttpResponse(200, payload)
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/GetMesh2" },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 4,
                maxCachedBytes = 1_000L,
                sizeOf = { it.size.toLong() },
            ) { it }

            assertEquals(100, cache.request(id1)!!.await().getOrThrow().size)
            assertEquals(100, cache.request(id2)!!.await().getOrThrow().size)
            assertEquals(100, cache.request(id3)!!.await().getOrThrow().size)
            assertEquals(100, cache.request(id4)!!.await().getOrThrow().size)

            // Touch id1 so id2 and id3 are the oldest entries.
            assertNotNull(cache.peek(id1))

            // Start an in-flight download that must not be cancelled or evicted by lowering the limit.
            val inFlightJob = cache.request(inFlightId)!!
            withTimeout(5_000) { enteredInFlight.await() }
            val versionBefore = cache.completionVersion

            cache.updateMaxCachedBytes(200L)

            assertEquals(200L, cache.maxCachedBytes)
            assertNull("oldest entry id2 must be evicted immediately", cache.peek(id2))
            assertNull("second oldest entry id3 must be evicted immediately", cache.peek(id3))
            assertNotNull("recently touched id1 must stay resident", cache.peek(id1))
            assertNotNull("newest completed id4 must stay resident", cache.peek(id4))
            assertTrue("eviction must bump completionVersion", cache.completionVersion > versionBefore)
            assertEquals("in-flight download must stay active", 1, cache.pending)

            releaseInFlight.complete(Unit)
            assertEquals(100, inFlightJob.await().getOrThrow().size)
            assertNotNull(cache.peek(inFlightId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun requestIsolatesDiskCacheIoOntoIoDispatcherAndDecodesOnComputeDispatcher() = runBlocking {
        val tempDir = Files.createTempDirectory("cap-cache-io-isolation").toFile()
        val computeSeq = AtomicInteger(0)
        val ioSeq = AtomicInteger(0)
        val computeDispatcher = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "cap-compute-${computeSeq.incrementAndGet()}").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val ioDispatcher = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "cap-io-${ioSeq.incrementAndGet()}").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + computeDispatcher)
        try {
            val callerThread = Thread.currentThread().name
            val diskReadThreads = CopyOnWriteArrayList<String>()
            val diskWriteThreads = CopyOnWriteArrayList<String>()
            val decodeThreads = CopyOnWriteArrayList<String>()

            val disk = DiskByteCache(tempDir, 1024L * 1024L)
            disk.pendingReader = {
                diskReadThreads += Thread.currentThread().name
                null
            }
            disk.backgroundWriter = { _, _, _, _ ->
                diskWriteThreads += Thread.currentThread().name
                false
            }

            val id = UUID.randomUUID()
            val httpCalls = AtomicInteger(0)
            val http = RecordingHttp {
                httpCalls.incrementAndGet()
                HttpResponse(200, "mesh-payload".toByteArray(Charsets.UTF_8))
            }

            val coldCache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/GetMesh2" },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 4,
                dispatcher = computeDispatcher,
                ioDispatcher = ioDispatcher,
                diskCache = disk,
                cacheKeyPrefix = "mesh",
            ) { bytes ->
                decodeThreads += Thread.currentThread().name
                bytes.toString(Charsets.UTF_8)
            }

            val coldDeferred = coldCache.request(id)!!
            assertFalse(
                "request() must not invoke DiskByteCache on caller thread",
                callerThread in diskReadThreads || callerThread in diskWriteThreads,
            )
            assertEquals("mesh-payload", coldDeferred.await().getOrThrow())
            assertEquals(1, httpCalls.get())
            assertTrue("diskCache.get must run on ioDispatcher: $diskReadThreads", diskReadThreads.isNotEmpty() && diskReadThreads.all { it.startsWith("cap-io-") })
            assertTrue("diskCache.put must run on ioDispatcher: $diskWriteThreads", diskWriteThreads.isNotEmpty() && diskWriteThreads.all { it.startsWith("cap-io-") })
            assertTrue("decode must run on computeDispatcher: $decodeThreads", decodeThreads.isNotEmpty() && decodeThreads.all { it.startsWith("cap-compute-") })

            diskReadThreads.clear()
            diskWriteThreads.clear()
            decodeThreads.clear()

            val warmCache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/GetMesh2" },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 4,
                dispatcher = computeDispatcher,
                ioDispatcher = ioDispatcher,
                diskCache = disk,
                cacheKeyPrefix = "mesh",
            ) { bytes ->
                decodeThreads += Thread.currentThread().name
                bytes.toString(Charsets.UTF_8)
            }

            val warmDeferred = warmCache.request(id)!!
            assertFalse(
                "warm request() must not invoke DiskByteCache on caller thread",
                callerThread in diskReadThreads,
            )
            assertEquals("mesh-payload", warmDeferred.await().getOrThrow())
            assertEquals("warm cache hit must not perform HTTP download", 1, httpCalls.get())
            assertTrue("warm diskCache.get must run on ioDispatcher: $diskReadThreads", diskReadThreads.isNotEmpty() && diskReadThreads.all { it.startsWith("cap-io-") })
            assertTrue("warm hit must not write to diskCache", diskWriteThreads.isEmpty())
            assertTrue("warm decode must run on computeDispatcher: $decodeThreads", decodeThreads.isNotEmpty() && decodeThreads.all { it.startsWith("cap-compute-") })
        } finally {
            scope.cancel()
            computeDispatcher.close()
            ioDispatcher.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun requestWithNullCapabilityDoesNotProbeDiskOnCallerThreadAndRetriesAfterMiss() = runBlocking {
        val tempDir = Files.createTempDirectory("cap-cache-null-cap").toFile()
        val computeDispatcher = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "nullcap-compute").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val ioDispatcher = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "nullcap-io").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + computeDispatcher)
        try {
            val callerThread = Thread.currentThread().name
            val diskReadThreads = CopyOnWriteArrayList<String>()
            val disk = DiskByteCache(tempDir, 1024L * 1024L, eagerScan = false)
            val cachedId = UUID.randomUUID()
            val missingId = UUID.randomUUID()
            disk.put("mesh_$cachedId", "cached-mesh".toByteArray(Charsets.UTF_8))

            disk.pendingReader = {
                diskReadThreads += Thread.currentThread().name
                null
            }

            val capabilityUrl = AtomicReference<String?>(null)
            val httpCalls = AtomicInteger(0)
            val http = RecordingHttp {
                httpCalls.incrementAndGet()
                HttpResponse(200, "downloaded-mesh".toByteArray(Charsets.UTF_8))
            }

            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { capabilityUrl.get() },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 4,
                dispatcher = computeDispatcher,
                ioDispatcher = ioDispatcher,
                diskCache = disk,
                cacheKeyPrefix = "mesh",
            ) { bytes -> bytes.toString(Charsets.UTF_8) }

            // 1. Warm hit with cap == null loads asynchronously on ioDispatcher without probing caller thread.
            val hitDeferred = cache.request(cachedId)
            assertNotNull("request with enabled diskCache must not return null when cap == null", hitDeferred)
            assertFalse("request must not probe DiskByteCache on caller thread", callerThread in diskReadThreads)
            assertEquals("cached-mesh", hitDeferred!!.await().getOrThrow())
            assertEquals(0, httpCalls.get())
            assertTrue(
                "diskCache.get must run on ioDispatcher: $diskReadThreads",
                diskReadThreads.isNotEmpty() && diskReadThreads.all { it.startsWith("nullcap-io") },
            )

            // 2. Disk miss with cap == null fails without poisoning cache[missingId].
            val missDeferred = cache.request(missingId)
            assertNotNull(missDeferred)
            val missResult = missDeferred!!.await()
            assertTrue("disk miss with null capability must fail", missResult.isFailure)
            assertNull("cache[id] must not be poisoned after null-capability disk miss", cache.failure(missingId))
            assertNull(cache.peek(missingId))
            assertEquals(0, httpCalls.get())

            // 3. Once capability arrives, subsequent request downloads normally.
            capabilityUrl.set("https://sim.example/cap/GetMesh2")
            val retryDeferred = cache.request(missingId)
            assertNotNull(retryDeferred)
            assertEquals("downloaded-mesh", retryDeferred!!.await().getOrThrow())
            assertEquals("downloaded-mesh", cache.peek(missingId))
            assertEquals(1, httpCalls.get())

            // 4. When cap == null and diskCache is disabled (or null), request returns null immediately.
            capabilityUrl.set(null)
            disk.enabled = false
            assertNull(cache.request(UUID.randomUUID()))

            val noDiskCache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { null },
                queryParam = "mesh_id",
                label = "Mesh",
                dispatcher = computeDispatcher,
                ioDispatcher = ioDispatcher,
                diskCache = null,
            ) { bytes -> bytes.toString(Charsets.UTF_8) }
            assertNull(noDiskCache.request(UUID.randomUUID()))
        } finally {
            scope.cancel()
            computeDispatcher.close()
            ioDispatcher.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun warmCacheBurstDoesNotStarveBoundedComputeDispatcher() = runBlocking {
        val tempDir = Files.createTempDirectory("cap-cache-starvation").toFile()
        val computeSeq = AtomicInteger(0)
        val ioSeq = AtomicInteger(0)
        val computeDispatcher = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "bounded-compute-${computeSeq.incrementAndGet()}").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val ioDispatcher = Executors.newFixedThreadPool(6) { r ->
            Thread(r, "bounded-io-${ioSeq.incrementAndGet()}").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + computeDispatcher)
        try {
            val disk = DiskByteCache(tempDir, 2L * 1024L * 1024L)
            val ids = List(12) { UUID.randomUUID() }
            val payload = ByteArray(4096) { 0x2A }
            for (id in ids) {
                disk.put("mesh_$id", payload)
            }

            val ioEntered = CountDownLatch(6)
            val releaseIo = CountDownLatch(1)
            val diskReadThreads = CopyOnWriteArrayList<String>()
            val decodeThreads = CopyOnWriteArrayList<String>()

            disk.pendingReader = {
                diskReadThreads += Thread.currentThread().name
                ioEntered.countDown()
                assertTrue("releaseIo latch timed out", releaseIo.await(5, TimeUnit.SECONDS))
                null
            }

            val http = RecordingHttp { HttpResponse(500, ByteArray(0)) }
            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/GetMesh2" },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 6,
                dispatcher = computeDispatcher,
                ioDispatcher = ioDispatcher,
                diskCache = disk,
                cacheKeyPrefix = "mesh",
            ) { bytes ->
                decodeThreads += Thread.currentThread().name
                bytes.size
            }

            val burst = ids.map { id -> cache.request(id)!! }
            assertTrue("all 6 concurrent disk reads should enter ioDispatcher", ioEntered.await(5, TimeUnit.SECONDS))

            // While all 6 disk reads are blocked on ioDispatcher, CPU tasks on the 2-thread compute pool must run freely.
            val cpuResults = withTimeout(5_000) {
                List(8) { index ->
                    scope.async(computeDispatcher) {
                        var acc = index.toLong()
                        for (i in 1..10_000) acc += i
                        acc
                    }
                }.map { it.await() }
            }
            assertEquals(8, cpuResults.size)

            releaseIo.countDown()
            val decodedSizes = withTimeout(5_000) { burst.map { it.await().getOrThrow() } }
            assertEquals(List(12) { 4096 }, decodedSizes)
            assertTrue("all disk reads must run on ioDispatcher: $diskReadThreads", diskReadThreads.all { it.startsWith("bounded-io-") })
            assertTrue("all decodes must run on computeDispatcher: $decodeThreads", decodeThreads.size == 12 && decodeThreads.all { it.startsWith("bounded-compute-") })
        } finally {
            scope.cancel()
            computeDispatcher.close()
            ioDispatcher.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun updateLimitsLowersAndRaisesNormalAndPriorityPermitsWithoutCancellingActiveRequests() = runBlocking {
        val activeNormal = AtomicInteger(0)
        val peakNormal = AtomicInteger(0)
        val activePriority = AtomicInteger(0)
        val peakPriority = AtomicInteger(0)
        val initialNormalIds = List(3) { UUID.randomUUID() }.toSet()
        val initialPriorityIds = List(2) { UUID.randomUUID() }.toSet()
        val initialNormalEntered = CountDownLatch(3)
        val initialPriorityEntered = CountDownLatch(2)
        val releaseInitial = CompletableDeferred<Unit>()
        val postNormalEntered = CountDownLatch(1)
        val releasePostNormal = CompletableDeferred<Unit>()
        val postPriorityEntered = CountDownLatch(1)
        val releasePostPriority = CompletableDeferred<Unit>()
        val postNormalIds = List(3) { UUID.randomUUID() }
        val postPriorityIds = List(2) { UUID.randomUUID() }
        val recordedMaxBytes = CopyOnWriteArrayList<Int>()

        val http = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                recordedMaxBytes += maxResponseBytes
                return when {
                    initialNormalIds.any { it.toString() in url } -> {
                        activeNormal.incrementAndGet()
                        try {
                            initialNormalEntered.countDown()
                            releaseInitial.await()
                            HttpResponse(200, byteArrayOf(1, 2, 3))
                        } finally {
                            activeNormal.decrementAndGet()
                        }
                    }

                    initialPriorityIds.any { it.toString() in url } -> {
                        activePriority.incrementAndGet()
                        try {
                            initialPriorityEntered.countDown()
                            releaseInitial.await()
                            HttpResponse(200, byteArrayOf(4, 5, 6))
                        } finally {
                            activePriority.decrementAndGet()
                        }
                    }

                    postNormalIds.any { it.toString() in url } -> {
                        val cur = activeNormal.incrementAndGet()
                        peakNormal.accumulateAndGet(cur, ::maxOf)
                        try {
                            postNormalEntered.countDown()
                            releasePostNormal.await()
                            HttpResponse(200, byteArrayOf(7, 8))
                        } finally {
                            activeNormal.decrementAndGet()
                        }
                    }

                    else -> {
                        val cur = activePriority.incrementAndGet()
                        peakPriority.accumulateAndGet(cur, ::maxOf)
                        try {
                            postPriorityEntered.countDown()
                            releasePostPriority.await()
                            HttpResponse(200, byteArrayOf(9, 10))
                        } finally {
                            activePriority.decrementAndGet()
                        }
                    }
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
            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/GetMesh2" },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 4,
                maxPriorityConcurrent = 2,
                maxResponseBytes = 1024,
            ) { it.size }

            val initNormalJobs = initialNormalIds.map { cache.request(it, highPriority = false)!! }
            val initPriorityJobs = initialPriorityIds.map { cache.request(it, highPriority = true)!! }
            assertTrue(initialNormalEntered.await(5, TimeUnit.SECONDS))
            assertTrue(initialPriorityEntered.await(5, TimeUnit.SECONDS))

            // Lower normal and priority permit ceilings and response byte cap while 5 requests are active.
            cache.updateLimits(maxConcurrent = 1, maxPriorityConcurrent = 1, maxResponseBytes = 64)
            assertEquals(1, cache.maxConcurrent)
            assertEquals(1, cache.maxPriorityConcurrent)
            assertEquals(64, cache.maxResponseBytes)

            // In-flight requests finish cleanly without cancellation or deadlock.
            releaseInitial.complete(Unit)
            for (job in initNormalJobs + initPriorityJobs) {
                assertEquals(3, withTimeout(5_000) { job.await().getOrThrow() })
            }

            // Subsequent requests obey the lowered permit ceiling of 1 and response cap of 64.
            recordedMaxBytes.clear()
            val postNormalJobs = postNormalIds.map { cache.request(it, highPriority = false)!! }
            val postPriorityJobs = postPriorityIds.map { cache.request(it, highPriority = true)!! }
            assertTrue(postNormalEntered.await(5, TimeUnit.SECONDS))
            assertTrue(postPriorityEntered.await(5, TimeUnit.SECONDS))
            assertEquals(1, activeNormal.get())
            assertEquals(1, activePriority.get())

            releasePostNormal.complete(Unit)
            releasePostPriority.complete(Unit)
            for (job in postNormalJobs + postPriorityJobs) {
                assertEquals(2, withTimeout(5_000) { job.await().getOrThrow() })
            }
            assertEquals(1, peakNormal.get())
            assertEquals(1, peakPriority.get())
            assertTrue("All post-downgrade gets must receive maxResponseBytes=64", recordedMaxBytes.all { it == 64 })
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun warmDiskCacheHitsCompleteWithoutWaitingForOccupiedNetworkPermits() = runBlocking {
        val tempDir = Files.createTempDirectory("cap-cache-warm-no-permit").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val disk = DiskByteCache(tempDir, 1024L * 1024L)
            val normalColdId = UUID.randomUUID()
            val normalWarmId = UUID.randomUUID()
            val priorityColdId = UUID.randomUUID()
            val priorityWarmId = UUID.randomUUID()
            disk.put("mesh_$normalWarmId", "warm-normal".toByteArray(Charsets.UTF_8))
            disk.put("mesh_$priorityWarmId", "warm-priority".toByteArray(Charsets.UTF_8))

            val normalColdEntered = CompletableDeferred<Unit>()
            val releaseNormalCold = CompletableDeferred<Unit>()
            val priorityColdEntered = CompletableDeferred<Unit>()
            val releasePriorityCold = CompletableDeferred<Unit>()
            val httpCalls = AtomicInteger(0)

            val http = RecordingHttp { req ->
                val _ = httpCalls.incrementAndGet()
                when {
                    normalColdId.toString() in req.url -> {
                        val _ = normalColdEntered.complete(Unit)
                        releaseNormalCold.await()
                        HttpResponse(200, "cold-normal".toByteArray(Charsets.UTF_8))
                    }

                    priorityColdId.toString() in req.url -> {
                        val _ = priorityColdEntered.complete(Unit)
                        releasePriorityCold.await()
                        HttpResponse(200, "cold-priority".toByteArray(Charsets.UTF_8))
                    }

                    else -> error("Warm disk hit must not invoke HTTP: ${req.url}")
                }
            }

            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/GetMesh2" },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 1,
                maxPriorityConcurrent = 1,
                diskCache = disk,
                cacheKeyPrefix = "mesh",
            ) { bytes -> bytes.toString(Charsets.UTF_8) }

            // Occupy the sole normal network permit and sole priority network permit.
            val normalColdJob = cache.request(normalColdId, highPriority = false)!!
            val priorityColdJob = cache.request(priorityColdId, highPriority = true)!!
            withTimeout(5_000) {
                normalColdEntered.await()
                priorityColdEntered.await()
            }

            // Warm disk hits on both lanes must complete without waiting for network permits.
            val normalWarmValue = withTimeout(5_000) {
                cache.request(normalWarmId, highPriority = false)!!.await().getOrThrow()
            }
            val priorityWarmValue = withTimeout(5_000) {
                cache.request(priorityWarmId, highPriority = true)!!.await().getOrThrow()
            }
            assertEquals("warm-normal", normalWarmValue)
            assertEquals("warm-priority", priorityWarmValue)
            assertEquals("warm disk hits must not trigger HTTP requests", 2, httpCalls.get())

            val _ = releaseNormalCold.complete(Unit)
            val _ = releasePriorityCold.complete(Unit)
            assertEquals("cold-normal", withTimeout(5_000) { normalColdJob.await().getOrThrow() })
            assertEquals("cold-priority", withTimeout(5_000) { priorityColdJob.await().getOrThrow() })
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun networkPermitIsReleasedBeforeDiskPersistence() = runBlocking {
        val tempDir = Files.createTempDirectory("cap-cache-permit-before-put").toFile()
        val ioSeq = AtomicInteger(0)
        val ioDispatcher = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "permit-put-io-${ioSeq.incrementAndGet()}").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val disk = DiskByteCache(tempDir, 1024L * 1024L)
            val firstId = UUID.randomUUID()
            val secondId = UUID.randomUUID()
            val firstWriteEntered = CountDownLatch(1)
            val releaseFirstWrite = CountDownLatch(1)
            val recordedDirGens = CopyOnWriteArrayList<Long?>()

            disk.backgroundWriter = { key, _, _, expectedDirGen ->
                recordedDirGens += expectedDirGen
                if (key == "mesh_$firstId") {
                    firstWriteEntered.countDown()
                    assertTrue("releaseFirstWrite latch timed out", releaseFirstWrite.await(5, TimeUnit.SECONDS))
                }
                false
            }

            val http = RecordingHttp { req ->
                val payload = if (firstId.toString() in req.url) "first-payload" else "second-payload"
                HttpResponse(200, payload.toByteArray(Charsets.UTF_8))
            }

            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/GetMesh2" },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 1,
                ioDispatcher = ioDispatcher,
                diskCache = disk,
                cacheKeyPrefix = "mesh",
            ) { bytes -> bytes.toString(Charsets.UTF_8) }

            val firstJob = cache.request(firstId)!!
            assertTrue("first request must reach diskCache.put", firstWriteEntered.await(5, TimeUnit.SECONDS))

            // While firstId is stalled inside diskCache.put, secondId must acquire the sole network permit and finish.
            val secondValue = withTimeout(5_000) { cache.request(secondId)!!.await().getOrThrow() }
            assertEquals("second-payload", secondValue)

            releaseFirstWrite.countDown()
            assertEquals("first-payload", withTimeout(5_000) { firstJob.await().getOrThrow() })
            assertEquals(2, recordedDirGens.size)
            assertTrue("expectedDirGeneration must be forwarded to diskCache.put", recordedDirGens.all { it != null })
        } finally {
            scope.cancel()
            ioDispatcher.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun networkPermitIsReleasedBeforeSynchronousDecode() = runBlocking {
        val computeSeq = AtomicInteger(0)
        val computeDispatcher = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "permit-decode-compute-${computeSeq.incrementAndGet()}").apply { isDaemon = true }
        }.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + computeDispatcher)
        try {
            val firstId = UUID.randomUUID()
            val secondId = UUID.randomUUID()
            val firstDecodeEntered = CountDownLatch(1)
            val releaseFirstDecode = CountDownLatch(1)

            val http = RecordingHttp { req ->
                val payload = if (firstId.toString() in req.url) "first-asset" else "second-asset"
                HttpResponse(200, payload.toByteArray(Charsets.UTF_8))
            }

            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { "https://sim.example/cap/GetMesh2" },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 1,
                dispatcher = computeDispatcher,
            ) { bytes ->
                val text = bytes.toString(Charsets.UTF_8)
                if (text == "first-asset") {
                    firstDecodeEntered.countDown()
                    assertTrue("releaseFirstDecode latch timed out", releaseFirstDecode.await(5, TimeUnit.SECONDS))
                }
                text
            }

            val firstJob = cache.request(firstId)!!
            assertTrue("first request must enter decode()", firstDecodeEntered.await(5, TimeUnit.SECONDS))

            // While firstId is blocked inside synchronous decode(), secondId must acquire the sole network permit and finish.
            val secondValue = withTimeout(5_000) { cache.request(secondId)!!.await().getOrThrow() }
            assertEquals("second-asset", secondValue)

            releaseFirstDecode.countDown()
            assertEquals("first-asset", withTimeout(5_000) { firstJob.await().getOrThrow() })
        } finally {
            scope.cancel()
            computeDispatcher.close()
        }
    }

    @Test
    fun diskMissWithNullCapabilityFailsWithoutWaitingForNetworkPermit() = runBlocking {
        val tempDir = Files.createTempDirectory("cap-cache-nullcap-no-permit").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val disk = DiskByteCache(tempDir, 1024L * 1024L)
            val coldId = UUID.randomUUID()
            val missingId = UUID.randomUUID()
            val capRef = AtomicReference<String?>("https://sim.example/cap/GetMesh2")
            val coldEntered = CompletableDeferred<Unit>()
            val releaseCold = CompletableDeferred<Unit>()

            val http = RecordingHttp {
                val _ = coldEntered.complete(Unit)
                releaseCold.await()
                HttpResponse(200, "cold-ok".toByteArray(Charsets.UTF_8))
            }

            val cache = CapabilityAssetCache(
                http = http,
                scope = scope,
                capability = { capRef.get() },
                queryParam = "mesh_id",
                label = "Mesh",
                maxConcurrent = 1,
                diskCache = disk,
                cacheKeyPrefix = "mesh",
            ) { bytes -> bytes.toString(Charsets.UTF_8) }

            val coldJob = cache.request(coldId)!!
            withTimeout(5_000) { coldEntered.await() }

            capRef.set(null)
            val missResult = withTimeout(5_000) { cache.request(missingId)!!.await() }
            assertTrue("disk miss with null capability must fail immediately", missResult.isFailure)
            assertNull("cache[id] must not retain failure for null-capability disk miss", cache.failure(missingId))

            val _ = releaseCold.complete(Unit)
            assertEquals("cold-ok", withTimeout(5_000) { coldJob.await().getOrThrow() })
        } finally {
            scope.cancel()
            tempDir.deleteRecursively()
        }
    }
}
